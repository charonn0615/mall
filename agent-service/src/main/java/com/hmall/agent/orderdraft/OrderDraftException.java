package com.hmall.agent.orderdraft;

/**
 * 订单草稿领域异常。
 *
 * <p>Controller 后续会把 errorCode 映射成稳定的 HTTP 错误响应，避免把
 * Redis、Jackson 或下游服务的内部异常直接暴露给用户。cause 只用于服务端
 * 日志和审计，不应被拼接进 Agent 的自然语言回复。</p>
 */
public class OrderDraftException extends RuntimeException {

    private final String errorCode;

    public OrderDraftException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public OrderDraftException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
