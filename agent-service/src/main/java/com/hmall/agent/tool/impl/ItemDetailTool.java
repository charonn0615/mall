package com.hmall.agent.tool.impl;

import com.hmall.agent.tool.AgentTool;
import com.hmall.agent.tool.ToolContext;
import com.hmall.agent.tool.ToolDefinition;
import com.hmall.agent.tool.ToolPermission;
import com.hmall.agent.tool.ToolResult;
import com.hmall.api.client.ItemClient;
import com.hmall.api.dto.ItemDTO;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 商品详情只读工具，通过现有批量查询契约读取单个商品。 */
@Component
public class ItemDetailTool implements AgentTool<Map<String, Object>, Map<String, Object>> {

    private final ItemClient itemClient;

    public ItemDetailTool(ItemClient itemClient) {
        this.itemClient = itemClient;
    }

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition(
                "getItemDetail",
                "查询指定商品的展示详情",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"itemId\"],\"properties\":{\"itemId\":{\"type\":\"integer\",\"minimum\":1}}}",
                ToolPermission.READ);
    }

    @Override
    public ToolResult<Map<String, Object>> execute(Map<String, Object> input, ToolContext context) {
        if (input == null || input.size() != 1 || !input.containsKey("itemId")) {
            return ToolResult.failure("INVALID_ARGUMENT", "必须提供商品 ID");
        }
        try {
            Long itemId = longValue(input.get("itemId"));
            if (itemId < 1) {
                return ToolResult.failure("INVALID_ARGUMENT", "商品 ID 不合法");
            }
            List<ItemDTO> items = itemClient.queryItemByIds(Collections.singleton(itemId));
            if (items == null || items.isEmpty()) {
                return ToolResult.failure("NOT_FOUND", "商品不存在");
            }
            ItemDTO item = items.get(0);
            Map<String, Object> result = ItemSearchTool.safeItem(item);
            result.put("description", item.getSpec());
            return ToolResult.success(result);
        } catch (IllegalArgumentException ex) {
            return ToolResult.failure("INVALID_ARGUMENT", "商品 ID 格式不合法");
        } catch (RuntimeException ex) {
            return ToolResult.failure("DOWNSTREAM_ERROR", "商品服务查询失败");
        }
    }

    private Long longValue(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("missing");
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        return Long.valueOf(String.valueOf(value));
    }
}
