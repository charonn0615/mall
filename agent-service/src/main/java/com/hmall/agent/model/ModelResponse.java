package com.hmall.agent.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 将模型文本、工具调用和受控失败统一封装，避免泄露适配器异常。 */
public final class ModelResponse {

    private final String text;
    private final List<ToolCall> toolCalls;
    private final String errorCode;
    private final String errorMessage;
    private final Integer promptTokens;
    private final Integer completionTokens;
    private final Integer totalTokens;

    private ModelResponse(String text, List<ToolCall> toolCalls, String errorCode,
                          String errorMessage, Integer promptTokens,
                          Integer completionTokens, Integer totalTokens) {
        this.text = text;
        this.toolCalls = toolCalls == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(toolCalls));
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.totalTokens = totalTokens;
    }

    public static ModelResponse text(String text, Integer promptTokens,
                                     Integer completionTokens, Integer totalTokens) {
        return new ModelResponse(text, Collections.emptyList(), null, null,
                promptTokens, completionTokens, totalTokens);
    }

    public static ModelResponse toolCalls(List<ToolCall> toolCalls, String text,
                                          Integer promptTokens, Integer completionTokens,
                                          Integer totalTokens) {
        return new ModelResponse(text, toolCalls, null, null,
                promptTokens, completionTokens, totalTokens);
    }

    public static ModelResponse failure(String errorCode, String errorMessage) {
        return new ModelResponse(null, Collections.emptyList(), errorCode, errorMessage,
                null, null, null);
    }

    public boolean isFailure() {
        return errorCode != null;
    }

    public String getText() {
        return text;
    }

    public List<ToolCall> getToolCalls() {
        return toolCalls;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public Integer getTotalTokens() {
        return totalTokens;
    }
}
