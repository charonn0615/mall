package com.hmall.agent.api.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** POST /agent/chat 的同步响应。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AgentChatResponse {

    private String conversationId;
    private String message;
    private List<ToolCallView> toolCalls = new ArrayList<>();
    private String traceId;
}
