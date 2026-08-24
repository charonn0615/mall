package com.hmall.agent.tool;

import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.tool.impl.CartQueryTool;
import com.hmall.agent.tool.impl.ItemDetailTool;
import com.hmall.agent.tool.impl.ItemSearchTool;
import com.hmall.agent.tool.impl.OrderQueryTool;
import com.hmall.api.client.CartClient;
import com.hmall.api.client.ItemClient;
import com.hmall.api.client.OrderClient;
import com.hmall.api.dto.ItemDTO;
import com.hmall.api.dto.OrderSummaryDTO;
import com.hmall.common.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 工具执行器安全回归：白名单、身份、越权、超时和写操作隔离。 */
class ToolExecutorTest {

    @AfterEach
    void clearUser() {
        UserContext.removeUser();
    }

    @Test
    void onlyFiveReadToolsAreRegistered() {
        ItemClient itemClient = mock(ItemClient.class);
        CartClient cartClient = mock(CartClient.class);
        OrderClient orderClient = mock(OrderClient.class);
        ToolRegistry registry = new ToolRegistry(Arrays.asList(
                new ItemSearchTool(itemClient),
                new ItemDetailTool(itemClient),
                new CartQueryTool(cartClient),
                new OrderQueryTool(orderClient),
                new com.hmall.agent.tool.impl.PayStatusTool(mock(com.hmall.api.client.PayClient.class))));

        assertThat(registry.size()).isEqualTo(5);
        assertThat(registry.definitions()).allMatch(definition -> definition.getPermission() == ToolPermission.READ);
        assertThat(registry.find("deleteOrder")).isEmpty();
    }

    @Test
    void duplicateToolNameIsRejected() {
        AgentTool<Map<String, Object>, Object> first = tool("same");
        AgentTool<Map<String, Object>, Object> second = tool("same");

        assertThatThrownBy(() -> new ToolRegistry(Arrays.asList(first, second)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void missingUserContextIsRejectedBeforeClientCall() {
        CartClient cartClient = mock(CartClient.class);
        ToolExecutor executor = executor(new ToolRegistry(Collections.singletonList(new CartQueryTool(cartClient))));

        ToolResult<?> result = executor.execute("queryMyCart", Collections.emptyMap(), "t-1", "c-1", 1);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("UNAUTHORIZED");
        verify(cartClient, never()).queryMyCart();
    }

    @Test
    void forgedUserIdIsIgnoredAndCurrentUserIsUsed() {
        UserContext.setUser(42L);
        CartClient cartClient = mock(CartClient.class);
        when(cartClient.queryMyCart()).thenReturn(Collections.emptyList());
        ToolExecutor executor = executor(new ToolRegistry(Collections.singletonList(new CartQueryTool(cartClient))));
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("userId", 999L);

        ToolResult<?> result = executor.execute("queryMyCart", arguments, "t-1", "c-1", 1);

        assertThat(result.isSuccess()).isTrue();
        verify(cartClient).queryMyCart();
    }

    @Test
    void unknownArgumentsAndMissingArgumentsAreRejected() {
        UserContext.setUser(42L);
        ItemClient itemClient = mock(ItemClient.class);
        ToolExecutor executor = executor(new ToolRegistry(Collections.singletonList(new ItemDetailTool(itemClient))));
        Map<String, Object> unknown = new HashMap<>();
        unknown.put("itemId", 1L);
        unknown.put("url", "http://example.com");

        ToolResult<?> unknownResult = executor.execute("getItemDetail", unknown, "t-1", "c-1", 1);
        ToolResult<?> missingResult = executor.execute("getItemDetail", Collections.emptyMap(), "t-1", "c-1", 1);

        assertThat(unknownResult.getErrorCode()).isEqualTo("INVALID_ARGUMENT");
        assertThat(missingResult.getErrorCode()).isEqualTo("INVALID_ARGUMENT");
        verify(itemClient, never()).queryItemByIds(anyCollection());
    }

    @Test
    void crossUserOrderIsForbiddenEvenWhenOrderClientReturnsData() {
        UserContext.setUser(42L);
        OrderClient orderClient = mock(OrderClient.class);
        OrderSummaryDTO order = new OrderSummaryDTO();
        order.setId(100L);
        order.setUserId(999L);
        when(orderClient.queryMyOrder(100L)).thenReturn(order);
        ToolExecutor executor = executor(new ToolRegistry(Collections.singletonList(new OrderQueryTool(orderClient))));
        Map<String, Object> arguments = Collections.singletonMap("orderId", 100L);

        ToolResult<?> result = executor.execute("queryMyOrder", arguments, "t-1", "c-1", 1);

        assertThat(result.getErrorCode()).isEqualTo("FORBIDDEN");
    }

    @Test
    void downstreamFailureIsStructuredAndDoesNotCallWriteMethods() {
        UserContext.setUser(42L);
        ItemClient itemClient = mock(ItemClient.class);
        when(itemClient.searchItems(any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new RuntimeException("downstream 500"));
        ToolExecutor executor = executor(new ToolRegistry(Collections.singletonList(new ItemSearchTool(itemClient))));
        Map<String, Object> arguments = Collections.singletonMap("key", "耳机");

        ToolResult<?> result = executor.execute("searchItems", arguments, "t-1", "c-1", 1);

        assertThat(result.getErrorCode()).isEqualTo("DOWNSTREAM_ERROR");
        verify(itemClient, never()).deductStock(anyList());
        verify(itemClient, never()).restoreStockByDetails(anyList());
    }

    @Test
    void toolRoundLimitAndTimeoutReturnStructuredErrors() {
        UserContext.setUser(42L);
        AgentProperties properties = new AgentProperties();
        properties.setMaxToolRounds(1);
        properties.setToolTimeoutMs(20);
        ToolRegistry registry = new ToolRegistry(Collections.singletonList(tool("slow")));
        ToolExecutor executor = new ToolExecutor(registry, properties);

        ToolResult<?> roundResult = executor.execute("slow", Collections.emptyMap(), "t-1", "c-1", 2);
        ToolResult<?> timeoutResult = executor.execute("slow", Collections.emptyMap(), "t-1", "c-1", 1);

        assertThat(roundResult.getErrorCode()).isEqualTo("TOOL_ROUND_LIMIT");
        assertThat(timeoutResult.getErrorCode()).isEqualTo("TOOL_TIMEOUT");
    }

    private ToolExecutor executor(ToolRegistry registry) {
        return new ToolExecutor(registry, new AgentProperties());
    }

    private AgentTool<Map<String, Object>, Object> tool(String name) {
        return new AgentTool<Map<String, Object>, Object>() {
            @Override
            public ToolDefinition definition() {
                return new ToolDefinition(name, name, "{}", ToolPermission.READ);
            }

            @Override
            public ToolResult<Object> execute(Map<String, Object> input, ToolContext context) {
                if ("slow".equals(name)) {
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                return ToolResult.success(null);
            }
        };
    }
}
