package com.hmall.agent.model;

import com.hmall.agent.tool.ToolDefinition;

import java.util.List;

/** 模型供应商的最小抽象，编排层不依赖具体 SDK 或 HTTP 协议。 */
public interface ChatModel {

    ModelResponse complete(List<ChatMessage> messages,
                           List<ToolDefinition> tools,
                           String traceId);
}
