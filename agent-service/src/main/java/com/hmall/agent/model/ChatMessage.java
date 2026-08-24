package com.hmall.agent.model;

/** 模型上下文中的统一消息结构，保留 toolName 以兼容 Chat Completions 协议。 */
public final class ChatMessage {

    private final String role;
    private final String content;
    private final String toolName;

    public ChatMessage(String role, String content) {
        this(role, content, null);
    }

    public ChatMessage(String role, String content, String toolName) {
        this.role = role;
        this.content = content;
        this.toolName = toolName;
    }

    public static ChatMessage system(String content) {
        return new ChatMessage("system", content);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage("user", content);
    }

    public static ChatMessage assistant(String content) {
        return new ChatMessage("assistant", content);
    }

    public static ChatMessage tool(String toolName, String content) {
        return new ChatMessage("tool", content, toolName);
    }

    public String getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public String getToolName() {
        return toolName;
    }
}
