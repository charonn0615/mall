package com.hmall.agent.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmall.agent.api.dto.AgentChatResponse;
import com.hmall.agent.api.dto.ToolCallView;
import com.hmall.agent.audit.AgentAuditRecord;
import com.hmall.agent.audit.AgentAuditService;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.conversation.ConversationException;
import com.hmall.agent.conversation.ConversationService;
import com.hmall.agent.model.ChatMessage;
import com.hmall.agent.model.ChatModel;
import com.hmall.agent.model.ModelResponse;
import com.hmall.agent.model.ToolCall;
import com.hmall.agent.tool.ToolDefinition;
import com.hmall.agent.tool.ToolExecutor;
import com.hmall.agent.tool.ToolRegistry;
import com.hmall.agent.tool.ToolResult;
import com.hmall.common.utils.UserContext;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Agent 主循环：会话上下文 → 模型 → 白名单工具 → 工具结果 → 模型。 */
@Component
public class AgentOrchestrator {

    private final ChatModel chatModel;
    private final ToolExecutor toolExecutor;
    private final ToolRegistry toolRegistry;
    private final ConversationService conversationService;
    private final AgentProperties properties;
    private final ObjectMapper objectMapper;
    private final AgentAuditService auditService;

    /**
     * Spring 使用的完整构造器，确保模型调用也进入统一审计链路。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public AgentOrchestrator(ChatModel chatModel, ToolExecutor toolExecutor,
                             ToolRegistry toolRegistry, ConversationService conversationService,
                             AgentProperties properties, ObjectMapper objectMapper,
                             AgentAuditService auditService) {
        this.chatModel = chatModel;
        this.toolExecutor = toolExecutor;
        this.toolRegistry = toolRegistry;
        this.conversationService = conversationService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
    }

    /**
     * 保留给不启动 Spring 的编排单元测试使用；生产容器会注入审计服务。
     */
    public AgentOrchestrator(ChatModel chatModel, ToolExecutor toolExecutor,
                             ToolRegistry toolRegistry, ConversationService conversationService,
                             AgentProperties properties, ObjectMapper objectMapper) {
        this(chatModel, toolExecutor, toolRegistry, conversationService,
                properties, objectMapper, null);
    }

    public AgentChatResponse chat(String conversationId, String message, String traceId) {
        // 身份再次从 ThreadLocal 获取，避免调用方或模型伪造用户 ID。
        Long userId = UserContext.getUser();
        String actualTraceId = hasText(traceId) ? traceId : "agent-" + UUID.randomUUID();
        if (userId == null) {
            return response(conversationId, "登录状态已失效，请重新登录。", actualTraceId, new ArrayList<>());
        }

        List<ChatMessage> messages;
        try {
            messages = conversationService.load(userId, conversationId);
        } catch (ConversationException ex) {
            // Redis 不可用或会话数据损坏时返回稳定提示，不把存储异常堆栈暴露给 HTTP 客户端。
            return response(conversationId, conversationFailureMessage(ex), actualTraceId,
                    new ArrayList<>());
        }
        if (messages.isEmpty()) {
            messages.add(ChatMessage.system(AgentSystemPrompt.content()));
        }
        messages.add(ChatMessage.user(message));
        List<ToolCallView> toolCallViews = new ArrayList<>();
        List<ToolDefinition> definitions = toolRegistry.definitions();

        for (int round = 1; round <= properties.getMaxToolRounds(); round++) {
            long modelStartedAt = System.nanoTime();
            ModelResponse modelResponse;
            try {
                modelResponse = chatModel.complete(messages, definitions, actualTraceId);
            } catch (RuntimeException ex) {
                // 模型适配器异常不能穿透到 HTTP 层；只保留稳定错误码和审计耗时。
                auditModel(actualTraceId, conversationId, modelStartedAt,
                        ModelResponse.failure("MODEL_UNAVAILABLE", "model call failed"), messages, definitions);
                return saveAndRespond(userId, conversationId, messages, conversationId,
                        "模型服务暂时不可用，请稍后重试。", actualTraceId, toolCallViews);
            }
            auditModel(actualTraceId, conversationId, modelStartedAt,
                    modelResponse, messages, definitions);
            if (modelResponse == null || modelResponse.isFailure()) {
                return saveAndRespond(userId, conversationId, messages, conversationId,
                        modelFailureMessage(modelResponse), actualTraceId, toolCallViews);
            }

            if (hasText(modelResponse.getText())) {
                messages.add(ChatMessage.assistant(modelResponse.getText()));
            }
            if (modelResponse.getToolCalls().isEmpty()) {
                if (!hasText(modelResponse.getText())) {
                    return saveAndRespond(userId, conversationId, messages, conversationId,
                            "模型没有返回有效内容，请稍后重试。", actualTraceId, toolCallViews);
                }
                return saveAndRespond(userId, conversationId, messages, conversationId,
                        modelResponse.getText(), actualTraceId, toolCallViews);
            }

            boolean invalidTool = false;
            for (ToolCall call : modelResponse.getToolCalls()) {
                // 编排层不直接访问 Feign Client，每个调用都必须经过 ToolExecutor。
                ToolResult<?> result = toolExecutor.execute(
                        call.getName(), call.getArguments(), actualTraceId, conversationId, round);
                toolCallViews.add(new ToolCallView(call.getName(), result.isSuccess(), result.getErrorCode()));
                messages.add(ChatMessage.tool(call.getName(), safeResultJson(result)));
                if ("UNKNOWN_TOOL".equals(result.getErrorCode())) {
                    invalidTool = true;
                }
            }
            if (invalidTool) {
                return saveAndRespond(userId, conversationId, messages, conversationId,
                        "请求的工具不在允许列表中，本次查询已停止。",
                        actualTraceId, toolCallViews);
            }
        }

        return saveAndRespond(userId, conversationId, messages, conversationId,
                "查询步骤已达到上限，请缩小问题范围后重试。", actualTraceId, toolCallViews);
    }

    /**
     * 保存响应前的会话快照，并把 Redis 故障转换成稳定的业务提示。
     *
     * <p>只读 Agent 不应因为 Redis 临时故障而把底层连接地址、序列化
     * 堆栈或 Key 细节返回给用户。这里仍返回本轮模型结果，但明确提示
     * 会话没有可靠落盘，下一次请求应重新尝试。</p>
     */
    private AgentChatResponse saveAndRespond(Long userId, String storageConversationId,
                                              List<ChatMessage> messages,
                                              String responseConversationId,
                                              String responseMessage, String traceId,
                                              List<ToolCallView> toolCalls) {
        try {
            conversationService.save(userId, storageConversationId, messages);
            return response(responseConversationId, responseMessage, traceId, toolCalls);
        } catch (ConversationException ex) {
            return response(responseConversationId, conversationFailureMessage(ex), traceId, toolCalls);
        }
    }

    /** 将会话错误码映射为用户可理解且不泄露内部实现的提示。 */
    private String conversationFailureMessage(ConversationException exception) {
        if (exception != null && "CONVERSATION_INVALID".equals(exception.getErrorCode())) {
            return "会话标识无效，请重新打开会话。";
        }
        if (exception != null && "CONVERSATION_TOO_LARGE".equals(exception.getErrorCode())) {
            return "会话内容过长，请新建会话后重试。";
        }
        return "会话存储暂时不可用，请稍后重试。";
    }

    /**
     * 写入一次模型调用的结构化审计记录。
     *
     * <p>这里只记录消息条数和工具定义数量，不记录用户原话或完整工具
     * 结果；Token 统计直接采用模型返回值，缺失时保持 null，避免伪造精度。</p>
     */
    private void auditModel(String traceId, String conversationId, long startedAt,
                            ModelResponse response, List<ChatMessage> messages,
                            List<ToolDefinition> definitions) {
        if (auditService == null) {
            return;
        }
        auditService.record(AgentAuditRecord.builder()
                .traceId(traceId)
                .userId(UserContext.getUser())
                .conversationId(conversationId)
                .modelName(properties.getModelName())
                .durationMs(java.util.concurrent.TimeUnit.NANOSECONDS
                        .toMillis(System.nanoTime() - startedAt))
                .success(response != null && !response.isFailure())
                .errorCode(response == null ? "MODEL_NULL_RESPONSE" : response.getErrorCode())
                .parameterSummary("{messageCount=" + messages.size()
                        + ",toolDefinitionCount=" + definitions.size() + "}")
                .promptTokens(response == null ? null : response.getPromptTokens())
                .completionTokens(response == null ? null : response.getCompletionTokens())
                .totalTokens(response == null ? null : response.getTotalTokens())
                .build());
    }

    private String safeResultJson(ToolResult<?> result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("success", result.isSuccess());
        if (result.isSuccess()) {
            payload.put("data", result.getData());
        } else {
            payload.put("errorCode", result.getErrorCode());
            payload.put("message", result.getMessage());
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            return "{\"success\":false,\"errorCode\":\"SERIALIZATION_ERROR\"}";
        }
    }

    private String modelFailureMessage(ModelResponse response) {
        if (response != null && "MODEL_NOT_CONFIGURED".equals(response.getErrorCode())) {
            return "模型服务尚未配置，暂时无法回答。";
        }
        return "模型服务暂时不可用，请稍后重试。";
    }

    private AgentChatResponse response(String conversationId, String message,
                                       String traceId, List<ToolCallView> toolCalls) {
        return new AgentChatResponse(conversationId, message, toolCalls, traceId);
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
