package com.hmall.agent.tool.impl;

import com.hmall.agent.tool.AgentTool;
import com.hmall.agent.tool.ToolContext;
import com.hmall.agent.tool.ToolDefinition;
import com.hmall.agent.tool.ToolPermission;
import com.hmall.agent.tool.ToolResult;
import com.hmall.api.client.CartClient;
import com.hmall.api.dto.CartItemDTO;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 当前用户购物车只读工具，不接受任何用户 ID 或修改参数。 */
@Component
public class CartQueryTool implements AgentTool<Map<String, Object>, Map<String, Object>> {

    private final CartClient cartClient;

    public CartQueryTool(CartClient cartClient) {
        this.cartClient = cartClient;
    }

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition(
                "queryMyCart",
                "查询当前登录用户的购物车摘要",
                "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{}}",
                ToolPermission.READ);
    }

    @Override
    public ToolResult<Map<String, Object>> execute(Map<String, Object> input, ToolContext context) {
        if (input == null || !input.isEmpty()) {
            return ToolResult.failure("INVALID_ARGUMENT", "购物车查询不接受参数");
        }
        try {
            List<CartItemDTO> items = cartClient.queryMyCart();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("items", items == null ? Collections.emptyList() : items.stream()
                    .map(this::safeCartItem)
                    .collect(Collectors.toList()));
            return ToolResult.success(result);
        } catch (RuntimeException ex) {
            return ToolResult.failure("DOWNSTREAM_ERROR", "购物车服务查询失败");
        }
    }

    private Map<String, Object> safeCartItem(CartItemDTO item) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("itemId", item.getItemId());
        result.put("name", item.getName());
        result.put("quantity", item.getNum());
        result.put("price", item.getNewPrice() == null ? item.getPrice() : item.getNewPrice());
        return result;
    }
}
