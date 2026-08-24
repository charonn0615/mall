package com.hmall.agent.orderdraft;

import com.hmall.common.exception.CommonException;

/**
 * 订单草稿领域异常。
 *
 * <p>Controller 后续会把 errorCode 映射成稳定的 HTTP 错误响应，避免把
 * Redis、Jackson 或下游服务的内部异常直接暴露给用户。cause 只用于服务端
 * 日志和审计，不应被拼接进 Agent 的自然语言回复。</p>
 */
public class OrderDraftException extends CommonException {

    private final String errorCode;

    public OrderDraftException(String errorCode, String message) {
        super(message, httpCode(errorCode));
        this.errorCode = errorCode;
    }

    public OrderDraftException(String errorCode, String message, Throwable cause) {
        super(message, cause, httpCode(errorCode));
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }

    /**
     * 让公共异常处理器返回稳定 HTTP 状态，同时保留业务 errorCode 给审计。
     * 未特别定义的错误默认按 400 处理，Redis 不可用和下游故障则返回 503/502，
     * 不把底层异常堆栈返回给前端。
     */
    private static int httpCode(String errorCode) {
        if ("DRAFT_NOT_FOUND".equals(errorCode)) {
            return 404;
        }
        if ("DRAFT_FORBIDDEN".equals(errorCode)
                || "ADDRESS_NOT_OWNED".equals(errorCode)) {
            return 403;
        }
        if ("DRAFT_EXPIRED".equals(errorCode)
                || "DRAFT_INVALID_STATE".equals(errorCode)
                || "DRAFT_CONCURRENT".equals(errorCode)
                || "PRICE_CHANGED".equals(errorCode)
                || "STOCK_CHANGED".equals(errorCode)
                || "IDEMPOTENCY_CONFLICT".equals(errorCode)) {
            return 409;
        }
        if ("DRAFT_UNAVAILABLE".equals(errorCode)) {
            return 503;
        }
        if ("DOWNSTREAM_ERROR".equals(errorCode)) {
            return 502;
        }
        if ("ORDER_CREATE_FAILED".equals(errorCode)
                || "FEATURE_DISABLED".equals(errorCode)) {
            return 503;
        }
        return 400;
    }
}
