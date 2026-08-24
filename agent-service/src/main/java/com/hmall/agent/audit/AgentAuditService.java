package com.hmall.agent.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Agent 结构化审计服务。
 *
 * <p>MVP 只输出 JSON 结构化日志，不新增业务数据库，也不把审计能力
 * 混入订单、支付或库存事务。模型和工具调用都通过同一个入口记录，
 * 便于按 traceId 串联一次请求的耗时、成功状态、错误码和 Token 统计。</p>
 *
 * <p>脱敏在日志序列化之前执行，并且采用“字段名 + 内容模式”双重策略：
 * 敏感字段即使值不是常见格式也会被替换；银行卡号等没有字段名的值，
 * 也会被数字模式识别。审计失败不能影响用户查询，但会输出固定错误，
 * 严禁把原始记录作为异常消息再次打印。</p>
 */
@Component
public class AgentAuditService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AGENT_AUDIT");
    private static final String REDACTED = "[REDACTED]";
    private static final int MAX_SUMMARY_LENGTH = 1000;

    /** 常见敏感字段的规范化名称，支持 password/token/apiKey 等大小写变体。 */
    private static final Pattern SENSITIVE_FIELD = Pattern.compile(
            "password|token|authorization|apikey|bankcard|cardnumber|secret",
            Pattern.CASE_INSENSITIVE);

    /** 13～19 位连续数字用于覆盖常见银行卡号，避免把完整卡号写入日志。 */
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)\\d{13,19}(?!\\d)");

    /**
     * 覆盖已经被拼成短文本的 key=value 参数摘要。
     *
     * <p>审计服务通常接收的是字符串而不是完整 Map，因此不能只依赖
     * 字段名判断敏感性。这个模式会先替换 password=、token=、apiKey=
     * 等常见键后面的值，再执行银行卡号模式，防止调用方把敏感值拼接
     * 到普通摘要里绕过字段级脱敏。</p>
     */
    private static final Pattern SENSITIVE_ASSIGNMENT = Pattern.compile(
            "(?i)(password|token|authorization|apiKey|secret|bankCard|cardNumber)"
                    + "\\s*[:=]\\s*([^,;\\s}]+)");

    private final ObjectMapper objectMapper;

    public AgentAuditService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 脱敏并写出单行 JSON 审计日志。
     *
     * <p>日志字段使用固定顺序，方便日志平台解析和人工检索；字段值不
     * 直接拼接到日志模板中，因此换行等输入不会伪造新的日志行。</p>
     */
    public void record(AgentAuditRecord record) {
        try {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("traceId", sanitizeText(record == null ? null : record.getTraceId()));
            fields.put("userId", record == null ? null : record.getUserId());
            fields.put("conversationId", sanitizeText(record == null ? null : record.getConversationId()));
            fields.put("modelName", sanitizeText(record == null ? null : record.getModelName()));
            fields.put("toolName", sanitizeText(record == null ? null : record.getToolName()));
            fields.put("durationMs", record == null ? 0 : Math.max(0, record.getDurationMs()));
            fields.put("success", record != null && record.isSuccess());
            fields.put("errorCode", sanitizeText(record == null ? null : record.getErrorCode()));
            fields.put("parameterSummary", sanitizeText(record == null ? null : record.getParameterSummary()));
            fields.put("promptTokens", record == null ? null : record.getPromptTokens());
            fields.put("completionTokens", record == null ? null : record.getCompletionTokens());
            fields.put("totalTokens", record == null ? null : record.getTotalTokens());
            AUDIT_LOG.info("agent_audit {}", objectMapper.writeValueAsString(fields));
        } catch (Exception ex) {
            // 审计不能阻断只读查询；这里不打印 record，避免脱敏失败时泄露原文。
            AUDIT_LOG.error("agent_audit_write_failed errorCode=AUDIT_SERIALIZATION_ERROR");
        }
    }

    /**
     * 对一段摘要执行统一脱敏。
     *
     * <p>当前参数摘要在调用方已经被限制为短文本，但这里再次截断，
     * 使未来新增调用点时仍不会因为大对象把日志打爆。</p>
     */
    public String redact(String summary) {
        return sanitizeText(summary);
    }

    /**
     * 判断字段名是否敏感，供未来 Map 参数摘要复用。
     */
    public boolean isSensitiveField(String fieldName) {
        return fieldName != null
                && SENSITIVE_FIELD.matcher(fieldName.toLowerCase(Locale.ROOT)).find();
    }

    /**
     * 对键值摘要执行字段级替换；该方法不返回原始敏感值。
     */
    public String redactField(String fieldName, String value) {
        return isSensitiveField(fieldName) ? REDACTED : sanitizeText(value);
    }

    /**
     * 执行不依赖调用方结构的字符串级脱敏。
     *
     * <p>先消除换行，再替换带敏感键名的赋值，最后替换独立银行卡号并
     * 截断摘要。处理顺序很重要：如果先截断，敏感值可能只被截成半段；
     * 如果不先消除换行，恶意输入可能伪造多条日志记录。</p>
     */
    private String sanitizeText(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.replace('\r', ' ').replace('\n', ' ');
        normalized = SENSITIVE_ASSIGNMENT.matcher(normalized)
                .replaceAll("$1=" + REDACTED);
        normalized = BANK_CARD.matcher(normalized).replaceAll(REDACTED);
        if (normalized.length() > MAX_SUMMARY_LENGTH) {
            normalized = normalized.substring(0, MAX_SUMMARY_LENGTH) + "...";
        }
        return normalized;
    }
}
