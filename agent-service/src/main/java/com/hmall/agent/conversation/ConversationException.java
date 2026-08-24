package com.hmall.agent.conversation;

/**
 * 会话读写的受控异常。
 *
 * <p>Redis、JSON 序列化和输入校验失败不能把底层异常堆栈直接返回给
 * 用户或模型。通过稳定的 errorCode 让上层返回可解释提示，同时把
 * 详细异常仅留在服务端审计/错误日志中。</p>
 */
public class ConversationException extends RuntimeException {

    private final String errorCode;

    public ConversationException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ConversationException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
