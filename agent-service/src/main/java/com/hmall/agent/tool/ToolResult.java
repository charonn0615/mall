package com.hmall.agent.tool;

/** 工具统一结果结构；失败只暴露稳定错误码，不携带异常堆栈。 */
public final class ToolResult<O> {

    private final boolean success;
    private final O data;
    private final String errorCode;
    private final String message;

    private ToolResult(boolean success, O data, String errorCode, String message) {
        this.success = success;
        this.data = data;
        this.errorCode = errorCode;
        this.message = message;
    }

    public static <O> ToolResult<O> success(O data) {
        return new ToolResult<>(true, data, null, null);
    }

    public static <O> ToolResult<O> failure(String errorCode, String message) {
        return new ToolResult<>(false, null, errorCode, message);
    }

    public boolean isSuccess() {
        return success;
    }

    public O getData() {
        return data;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getMessage() {
        return message;
    }
}
