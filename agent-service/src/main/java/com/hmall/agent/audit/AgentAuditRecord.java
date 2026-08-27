package com.hmall.agent.audit;

/**
 * 一条 Agent 模型、工具调用或订单草稿事件的审计记录。
 *
 * <p>该对象只表达审计字段，不保存完整用户消息、JWT、API Key、草稿确认
 * 令牌或下游异常堆栈。parameterSummary 只能是经过 AgentAuditService 脱敏
 * 后的摘要；订单草稿事件只记录 draftId、状态转换、核价结果、订单 ID 和
 * 幂等键哈希，绝不记录明文 Idempotency-Key 或确认锁令牌。</p>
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
    private final String draftId;
    private final String statusTransition;
    private final String repricingResult;
    private final String idempotencyKeyHash;
    private final Long orderId;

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
        this.draftId = builder.draftId;
        this.statusTransition = builder.statusTransition;
        this.repricingResult = builder.repricingResult;
        this.idempotencyKeyHash = builder.idempotencyKeyHash;
        this.orderId = builder.orderId;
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
    public String getDraftId() { return draftId; }
    public String getStatusTransition() { return statusTransition; }
    public String getRepricingResult() { return repricingResult; }
    public String getIdempotencyKeyHash() { return idempotencyKeyHash; }
    public Long getOrderId() { return orderId; }

    /**
     * Builder 让模型调用、工具调用和订单草稿事件可以只填各自相关字段，
     * 避免构造器参数顺序错误；未提供的可选字段由审计服务统一转换为
     * 空字符串或 null。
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
        private String draftId;
        private String statusTransition;
        private String repricingResult;
        private String idempotencyKeyHash;
        private Long orderId;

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
        public Builder draftId(String value) { this.draftId = value; return this; }
        public Builder statusTransition(String value) { this.statusTransition = value; return this; }
        public Builder repricingResult(String value) { this.repricingResult = value; return this; }
        public Builder idempotencyKeyHash(String value) { this.idempotencyKeyHash = value; return this; }
        public Builder orderId(Long value) { this.orderId = value; return this; }

        public AgentAuditRecord build() {
            return new AgentAuditRecord(this);
        }
    }
}
