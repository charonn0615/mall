package com.hmall.agent.audit;

/**
 * 一条 Agent 模型或工具调用的审计记录。
 *
 * <p>该对象只表达审计字段，不保存完整用户消息、JWT、API Key 或下游
 * 异常堆栈。parameterSummary 只能是经过 AgentAuditService 脱敏后的摘要，
 * 这样调用方不会因为“方便排障”而把原始敏感参数带进日志。</p>
 */
public final class AgentAuditRecord {

    private final String traceId;
    private final Long userId;
    private final String conversationId;
    private final String modelName;
    private final String toolName;
    private final long durationMs;
    private final boolean success;
    private final String errorCode;
    private final String parameterSummary;
    private final Integer promptTokens;
    private final Integer completionTokens;
    private final Integer totalTokens;

    private AgentAuditRecord(Builder builder) {
        this.traceId = builder.traceId;
        this.userId = builder.userId;
        this.conversationId = builder.conversationId;
        this.modelName = builder.modelName;
        this.toolName = builder.toolName;
        this.durationMs = builder.durationMs;
        this.success = builder.success;
        this.errorCode = builder.errorCode;
        this.parameterSummary = builder.parameterSummary;
        this.promptTokens = builder.promptTokens;
        this.completionTokens = builder.completionTokens;
        this.totalTokens = builder.totalTokens;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getTraceId() { return traceId; }
    public Long getUserId() { return userId; }
    public String getConversationId() { return conversationId; }
    public String getModelName() { return modelName; }
    public String getToolName() { return toolName; }
    public long getDurationMs() { return durationMs; }
    public boolean isSuccess() { return success; }
    public String getErrorCode() { return errorCode; }
    public String getParameterSummary() { return parameterSummary; }
    public Integer getPromptTokens() { return promptTokens; }
    public Integer getCompletionTokens() { return completionTokens; }
    public Integer getTotalTokens() { return totalTokens; }

    /**
     * Builder 让模型调用和工具调用可以只填各自相关字段，避免构造器参数
     * 顺序错误；未提供的可选字段由审计服务统一转换为空字符串或 null。
     */
    public static final class Builder {
        private String traceId;
        private Long userId;
        private String conversationId;
        private String modelName;
        private String toolName;
        private long durationMs;
        private boolean success;
        private String errorCode;
        private String parameterSummary;
        private Integer promptTokens;
        private Integer completionTokens;
        private Integer totalTokens;

        public Builder traceId(String value) { this.traceId = value; return this; }
        public Builder userId(Long value) { this.userId = value; return this; }
        public Builder conversationId(String value) { this.conversationId = value; return this; }
        public Builder modelName(String value) { this.modelName = value; return this; }
        public Builder toolName(String value) { this.toolName = value; return this; }
        public Builder durationMs(long value) { this.durationMs = value; return this; }
        public Builder success(boolean value) { this.success = value; return this; }
        public Builder errorCode(String value) { this.errorCode = value; return this; }
        public Builder parameterSummary(String value) { this.parameterSummary = value; return this; }
        public Builder promptTokens(Integer value) { this.promptTokens = value; return this; }
        public Builder completionTokens(Integer value) { this.completionTokens = value; return this; }
        public Builder totalTokens(Integer value) { this.totalTokens = value; return this; }

        public AgentAuditRecord build() {
            return new AgentAuditRecord(this);
        }
    }
}
