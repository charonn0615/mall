package com.hmall.agent.tool.impl;

import com.hmall.agent.tool.AgentTool;
import com.hmall.agent.tool.ToolContext;
import com.hmall.agent.tool.ToolDefinition;
import com.hmall.agent.tool.ToolPermission;
import com.hmall.agent.tool.ToolResult;
import com.hmall.api.client.ItemClient;
import com.hmall.api.dto.ItemDTO;
import com.hmall.api.dto.PageDTO;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 商品搜索只读工具，只把商品展示摘要返回给模型。 */
@Component
public class ItemSearchTool implements AgentTool<Map<String, Object>, Map<String, Object>> {

    private static final Set<String> ALLOWED_KEYS = new HashSet<>(Arrays.asList(
            "key", "category", "brand", "minPrice", "maxPrice", "pageNo", "pageSize"));

    private final ItemClient itemClient;

    public ItemSearchTool(ItemClient itemClient) {
        this.itemClient = itemClient;
    }

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition(
                "searchItems",
                "按关键词、品牌、类目和价格区间搜索商品",
                "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"key\":{\"type\":\"string\"},\"category\":{\"type\":\"string\"},\"brand\":{\"type\":\"string\"},\"minPrice\":{\"type\":\"integer\",\"minimum\":0},\"maxPrice\":{\"type\":\"integer\",\"minimum\":0},\"pageNo\":{\"type\":\"integer\",\"minimum\":1},\"pageSize\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":50}}}",
                ToolPermission.READ);
    }

    @Override
    public ToolResult<Map<String, Object>> execute(Map<String, Object> input, ToolContext context) {
        // 白名单校验先于参数转换，阻断 URL、SQL 和内部字段等任意扩展参数。
        if (input == null || input.isEmpty()) {
            return ToolResult.failure("INVALID_ARGUMENT", "搜索参数不能为空");
        }
        if (!ALLOWED_KEYS.containsAll(input.keySet())) {
            return ToolResult.failure("INVALID_ARGUMENT", "包含不支持的搜索参数");
        }
        try {
            String key = stringValue(input, "key");
            String category = stringValue(input, "category");
            String brand = stringValue(input, "brand");
            Integer minPrice = integerValue(input, "minPrice");
            Integer maxPrice = integerValue(input, "maxPrice");
            Integer pageNo = input.containsKey("pageNo") ? integerValue(input, "pageNo") : 1;
            Integer pageSize = input.containsKey("pageSize") ? integerValue(input, "pageSize") : 10;
            if (pageNo < 1 || pageSize < 1 || pageSize > 50
                    || minPrice != null && minPrice < 0
                    || maxPrice != null && maxPrice < 0
                    || minPrice != null && maxPrice != null && minPrice > maxPrice) {
                return ToolResult.failure("INVALID_ARGUMENT", "分页或价格区间不合法");
            }
            PageDTO<ItemDTO> page = itemClient.searchItems(
                    key, category, brand, minPrice, maxPrice, pageNo, pageSize);
            if (page == null) {
                return ToolResult.failure("DOWNSTREAM_ERROR", "商品服务未返回结果");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", page.getTotal());
            result.put("pages", page.getPages());
            result.put("items", safeItems(page.getList()));
            return ToolResult.success(result);
        } catch (IllegalArgumentException ex) {
            return ToolResult.failure("INVALID_ARGUMENT", "搜索参数格式不合法");
        } catch (RuntimeException ex) {
            return ToolResult.failure("DOWNSTREAM_ERROR", "商品服务查询失败");
        }
    }

    private String stringValue(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        if (text.length() > 100) {
            throw new IllegalArgumentException("text too long");
        }
        return text;
    }

    private Integer integerValue(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        return Integer.valueOf(String.valueOf(value));
    }

    private List<Map<String, Object>> safeItems(List<ItemDTO> items) {
        if (items == null) {
            return Collections.emptyList();
        }
        return items.stream().map(ItemSearchTool::safeItem).collect(Collectors.toList());
    }

    static Map<String, Object> safeItem(ItemDTO item) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", item.getId());
        result.put("name", item.getName());
        result.put("price", item.getPrice());
        result.put("brand", item.getBrand());
        result.put("category", item.getCategory());
        return result;
    }
}
