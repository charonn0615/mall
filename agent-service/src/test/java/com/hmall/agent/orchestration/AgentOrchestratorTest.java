package com.hmall.agent.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmall.agent.api.dto.AgentChatResponse;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.conversation.ConversationService;
import com.hmall.agent.model.ChatMessage;
import com.hmall.agent.model.ChatModel;
import com.hmall.agent.model.ModelResponse;
import com.hmall.agent.model.ToolCall;
import com.hmall.agent.tool.ToolExecutor;
import com.hmall.agent.tool.ToolRegistry;
import com.hmall.api.client.CartClient;
import com.hmall.api.client.ItemClient;
import com.hmall.api.client.OrderClient;
import com.hmall.api.client.PayClient;
import com.hmall.api.dto.ItemDTO;
import com.hmall.api.dto.PageDTO;
import com.hmall.common.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 使用 FakeChatModel 验证编排安全边界，不连接真实模型或下游服务。 */
class AgentOrchestratorTest {

    @AfterEach
    void clearUser() {
        UserContext.removeUser();
    }

    @Test
    void usesToolResultThenReturnsModelText() {
        UserContext.setUser(42L);
        ItemClient itemClient = mock(ItemClient.class);
        ItemDTO item = new ItemDTO();
        item.setId(7L);
        item.setName("蓝牙耳机");
        item.setPrice(9900);
        when(itemClient.searchItems("耳机", null, null, null, null, 1, 10))
                .thenReturn(new PageDTO<>(1L, 1L, Collections.singletonList(item)));

        FakeChatModel model = new FakeChatModel(
                ModelResponse.toolCalls(Collections.singletonList(
                        new ToolCall("call-1", "searchItems",
                                Collections.<String, Object>singletonMap("key", "耳机"))),
                        null, null, null, null),
                ModelResponse.text("我找到 1 件蓝牙耳机。", null, null, null));
        AgentOrchestrator orchestrator = orchestrator(model, itemClient);

        AgentChatResponse response = orchestrator.chat("c-1", "找耳机", "trace-1");

        assertThat(response.getMessage()).contains("蓝牙耳机");
        assertThat(response.getToolCalls()).hasSize(1);
        assertThat(response.getToolCalls().get(0).isSuccess()).isTrue();
        assertThat(model.seenMessages.get(0).get(0).getContent()).contains("不得创建订单");
        // 模型每轮都只能看到固定的五个只读工具定义。
        assertThat(model.seenTools).hasSize(5);
    }

    @Test
    void invalidToolStopsWithExplainableResponse() {
        UserContext.setUser(42L);
        FakeChatModel model = new FakeChatModel(ModelResponse.toolCalls(Collections.singletonList(
                new ToolCall("call-1", "deleteOrder", Collections.emptyMap())),
                null, null, null, null));
        AgentOrchestrator orchestrator = orchestrator(model, mock(ItemClient.class));

        AgentChatResponse response = orchestrator.chat("c-1", "删除订单", "trace-1");

        assertThat(response.getMessage()).contains("不在允许列表");
        assertThat(response.getToolCalls().get(0).getErrorCode()).isEqualTo("UNKNOWN_TOOL");
    }

    @Test
    void maxToolRoundsStopsRepeatedPlanning() {
        UserContext.setUser(42L);
        ItemClient itemClient = mock(ItemClient.class);
        when(itemClient.searchItems("耳机", null, null, null, null, 1, 10))
                .thenReturn(new PageDTO<>(0L, 0L, Collections.emptyList()));
        ModelResponse repeatedCall = ModelResponse.toolCalls(Collections.singletonList(
                new ToolCall("call-1", "searchItems",
                        Collections.<String, Object>singletonMap("key", "耳机"))),
                null, null, null, null);
        AgentProperties properties = new AgentProperties();
        properties.setMaxToolRounds(2);
        AgentOrchestrator orchestrator = orchestrator(properties, new FakeChatModel(repeatedCall, repeatedCall), itemClient);

        AgentChatResponse response = orchestrator.chat("c-1", "查耳机", "trace-1");

        assertThat(response.getMessage()).contains("达到上限");
        assertThat(response.getToolCalls()).hasSize(2);
    }

    @Test
    void modelFailureDoesNotExposeInternalDetails() {
        UserContext.setUser(42L);
        FakeChatModel model = new FakeChatModel(ModelResponse.failure("MODEL_UNAVAILABLE", "secret stack trace"));
        AgentOrchestrator orchestrator = orchestrator(model, mock(ItemClient.class));

        AgentChatResponse response = orchestrator.chat("c-1", "你好", "trace-1");

        assertThat(response.getMessage()).doesNotContain("secret stack trace");
        assertThat(response.getMessage()).contains("暂时不可用");
    }

    private AgentOrchestrator orchestrator(FakeChatModel model, ItemClient itemClient) {
        return orchestrator(new AgentProperties(), model, itemClient);
    }

    private AgentOrchestrator orchestrator(AgentProperties properties,
                                           FakeChatModel model, ItemClient itemClient) {
        CartClient cartClient = mock(CartClient.class);
        OrderClient orderClient = mock(OrderClient.class);
        PayClient payClient = mock(PayClient.class);
        ToolRegistry registry = new ToolRegistry(Arrays.asList(
                new com.hmall.agent.tool.impl.ItemSearchTool(itemClient),
                new com.hmall.agent.tool.impl.ItemDetailTool(itemClient),
                new com.hmall.agent.tool.impl.CartQueryTool(cartClient),
                new com.hmall.agent.tool.impl.OrderQueryTool(orderClient),
                new com.hmall.agent.tool.impl.PayStatusTool(payClient)));
        ToolExecutor executor = new ToolExecutor(registry, properties);
        ConversationService conversationService = mock(ConversationService.class);
        when(conversationService.load(42L, "c-1")).thenReturn(new ArrayList<>());
        return new AgentOrchestrator(model, executor, registry, conversationService,
                properties, new ObjectMapper());
    }

    private static class FakeChatModel implements ChatModel {
        private final Queue<ModelResponse> responses = new ArrayDeque<>();
        private final List<List<ChatMessage>> seenMessages = new java.util.ArrayList<>();
        private List<com.hmall.agent.tool.ToolDefinition> seenTools;

        private FakeChatModel(ModelResponse... responses) {
            this.responses.addAll(Arrays.asList(responses));
        }

        @Override
        public ModelResponse complete(List<ChatMessage> messages,
                                      List<com.hmall.agent.tool.ToolDefinition> tools,
                                      String traceId) {
            seenMessages.add(new ArrayList<>(messages));
            seenTools = tools;
            ModelResponse response = responses.poll();
            return response == null ? ModelResponse.text("完成", null, null, null) : response;
        }
    }
}
