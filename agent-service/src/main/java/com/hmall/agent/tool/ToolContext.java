package com.hmall.agent.tool;

/** 工具执行上下文；userId 由服务端 UserContext 提供，不由模型传入。 */
public final class ToolContext {

    private final Long userId;
    private final String traceId;
    private final String conversationId;

    public ToolContext(Long userId, String traceId, String conversationId) {
        this.userId = userId;
        this.traceId = traceId;
        this.conversationId = conversationId;
    }

    public Long getUserId() {
        return userId;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getConversationId() {
        return conversationId;
    }
}
