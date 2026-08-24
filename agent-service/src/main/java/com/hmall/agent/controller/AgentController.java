package com.hmall.agent.controller;

import com.hmall.agent.api.dto.AgentChatRequest;
import com.hmall.agent.api.dto.AgentChatResponse;
import com.hmall.agent.orchestration.AgentOrchestrator;
import com.hmall.common.utils.UserContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.validation.Valid;
import java.util.UUID;

/** 受网关保护的同步 Agent HTTP 入口，不提供 SSE/WebSocket 或写操作。 */
@Validated
@RestController
@RequestMapping("/agent")
public class AgentController {

    private final AgentOrchestrator orchestrator;

    public AgentController(AgentOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @PostMapping("/chat")
    public ResponseEntity<AgentChatResponse> chat(
            @Valid @RequestBody AgentChatRequest request,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        if (UserContext.getUser() == null) {
            // 即使绕过网关直接访问，也必须在服务端拒绝匿名请求。
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String actualTraceId = traceId == null || traceId.trim().isEmpty()
                ? "agent-" + UUID.randomUUID() : traceId;
        return ResponseEntity.ok(orchestrator.chat(
                request.getConversationId(), request.getMessage(), actualTraceId));
    }
}
