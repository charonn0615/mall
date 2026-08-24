package com.hmall.agent.api.dto;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Size;

/** POST /agent/chat 的最小请求体，不接受请求体 userId 作为身份来源。 */
@Data
public class AgentChatRequest {

    @NotBlank
    @Size(max = 64)
    private String conversationId;

    @NotBlank
    @Size(max = 4000)
    private String message;
}
