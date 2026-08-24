package com.hmall.agent.tool;

import com.hmall.agent.audit.AgentAuditRecord;
import com.hmall.agent.audit.AgentAuditService;
import com.hmall.agent.config.AgentProperties;
import com.hmall.common.utils.UserContext;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 工具安全边界：绑定用户、限制轮次、执行超时并统一隐藏下游异常。 */
@Component
public class ToolExecutor {

    private final ToolRegistry registry;
    private final AgentProperties properties;
    private final AgentAuditService auditService;
    private final ExecutorService executor;

    /**
     * Spring 使用的正式构造器。
     *
     * <p>审计服务作为执行器的最后一层旁路能力注入，不参与工具结果判定，
     * 因而即使日志系统故障，也不会把只读工具变成不可用。</p>
     */
    @org.springframework.beans.factory.annotation.Autowired
    public ToolExecutor(ToolRegistry registry, AgentProperties properties,
                        AgentAuditService auditService) {
        this.registry = registry;
        this.properties = properties;
        this.auditService = auditService;
        this.executor = createExecutor();
    }

    /**
     * 测试和离线调用使用的兼容构造器。
     *
     * <p>它显式关闭审计旁路，避免单元测试为了验证工具边界而必须启动
     * Spring 日志环境；生产 Spring 容器始终选择上面的三参数构造器。</p>
     */
    public ToolExecutor(ToolRegistry registry, AgentProperties properties) {
        this(registry, properties, null);
    }

    public ToolResult<?> execute(String toolName, Map<String, Object> arguments,
                                 String traceId, String conversationId, int round) {
        long startedAt = System.nanoTime();
        // 轮次校验先于查找和执行，避免模型绕过对话上限。
        if (round < 1 || round > properties.getMaxToolRounds()) {
            return audited(toolName, arguments, traceId, conversationId, startedAt,
                    ToolResult.failure("TOOL_ROUND_LIMIT", "工具调用轮次已达到上限"));
        }

        AgentTool<?, ?> tool = registry.find(toolName).orElse(null);
        if (tool == null) {
            return audited(toolName, arguments, traceId, conversationId, startedAt,
                    ToolResult.failure("UNKNOWN_TOOL", "不允许调用该工具"));
        }

        Long userId = UserContext.getUser();
        if (userId == null) {
            return audited(toolName, arguments, traceId, conversationId, startedAt,
                    ToolResult.failure("UNAUTHORIZED", "缺少登录用户上下文"));
        }

        if (arguments == null) {
            return audited(toolName, arguments, traceId, conversationId, startedAt,
                    ToolResult.failure("INVALID_ARGUMENT", "工具参数不能为空"));
        }

        // userId 只能来自 UserContext；模型携带的同名字段永远被丢弃。
        Map<String, Object> safeArguments = new HashMap<>(arguments);
        safeArguments.remove("userId");
        ToolContext context = new ToolContext(userId, traceId, conversationId);
        Future<ToolResult<?>> future = executor.submit(() -> invoke(tool, safeArguments, context));
        try {
            return audited(toolName, safeArguments, traceId, conversationId, startedAt,
                    future.get(Math.max(1, properties.getToolTimeoutMs()), TimeUnit.MILLISECONDS));
        } catch (TimeoutException ex) {
            future.cancel(true);
            return audited(toolName, safeArguments, traceId, conversationId, startedAt,
                    ToolResult.failure("TOOL_TIMEOUT", "工具调用超时"));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return audited(toolName, safeArguments, traceId, conversationId, startedAt,
                    ToolResult.failure("TOOL_INTERRUPTED", "工具调用被中断"));
        } catch (CancellationException ex) {
            return audited(toolName, safeArguments, traceId, conversationId, startedAt,
                    ToolResult.failure("TOOL_TIMEOUT", "工具调用超时"));
        } catch (ExecutionException ex) {
            return audited(toolName, safeArguments, traceId, conversationId, startedAt,
                    ToolResult.failure("DOWNSTREAM_ERROR", "下游查询失败"));
        }
    }

    /**
     * 记录工具调用并原样返回结果。
     *
     * <p>审计摘要只保留参数名和脱敏后的短值；绝不记录整个 arguments
     * 对象，避免未来新增字段时意外把密码、Token 或内部地址写进日志。</p>
     */
    private ToolResult<?> audited(String toolName, Map<String, Object> arguments,
                                  String traceId, String conversationId,
                                  long startedAt, ToolResult<?> result) {
        if (auditService != null) {
            StringBuilder summary = new StringBuilder("{");
            if (arguments != null) {
                boolean first = true;
                for (Map.Entry<String, Object> entry : arguments.entrySet()) {
                    if (!first) {
                        summary.append(',');
                    }
                    first = false;
                    String key = entry.getKey();
                    summary.append(key).append('=')
                            .append(auditService.redactField(key,
                                    entry.getValue() == null ? null : String.valueOf(entry.getValue())));
                }
            }
            summary.append('}');
            auditService.record(AgentAuditRecord.builder()
                    .traceId(traceId)
                    .userId(UserContext.getUser())
                    .conversationId(conversationId)
                    .toolName(toolName)
                    .durationMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt))
                    .success(result != null && result.isSuccess())
                    .errorCode(result == null ? "TOOL_NULL_RESULT" : result.getErrorCode())
                    .parameterSummary(summary.toString())
                    .build());
        }
        return result;
    }

    private ExecutorService createExecutor() {
        return Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "agent-tool-executor");
            thread.setDaemon(true);
            return thread;
        });
    }

    @SuppressWarnings("unchecked")
    private ToolResult<?> invoke(AgentTool<?, ?> tool, Map<String, Object> arguments, ToolContext context) {
        return ((AgentTool<Map<String, Object>, ?>) tool).execute(arguments, context);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
