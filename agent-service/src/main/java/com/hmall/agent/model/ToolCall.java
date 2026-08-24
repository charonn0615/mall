package com.hmall.agent.model;

import java.util.Collections;
import java.util.Map;

/** 模型请求执行的工具调用；arguments 永远是不可信的模型输入。 */
public final class ToolCall {

    private final String id;
    private final String name;
    private final Map<String, Object> arguments;

    public ToolCall(String id, String name, Map<String, Object> arguments) {
        this.id = id;
        this.name = name;
        this.arguments = arguments == null ? Collections.emptyMap() : arguments;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public Map<String, Object> getArguments() {
        return arguments;
    }
}
