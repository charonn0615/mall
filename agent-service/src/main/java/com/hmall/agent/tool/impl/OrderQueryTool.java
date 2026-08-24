package com.hmall.agent.tool.impl;

import com.hmall.agent.tool.AgentTool;
import com.hmall.agent.tool.ToolContext;
import com.hmall.agent.tool.ToolDefinition;
import com.hmall.agent.tool.ToolPermission;
import com.hmall.agent.tool.ToolResult;
import com.hmall.api.client.OrderClient;
import com.hmall.api.dto.OrderSummaryDTO;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 订单只读工具；下游 userId 仅用于归属校验，不会输出给模型。 */
@Component
public class OrderQueryTool implements AgentTool<Map<String, Object>, Map<String, Object>> {

    private final OrderClient orderClient;

    public OrderQueryTool(OrderClient orderClient) {
        this.orderClient = orderClient;
    }

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition(
                "queryMyOrder",
                "查询当前登录用户自己的订单摘要",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"orderId\"],\"properties\":{\"orderId\":{\"type\":\"integer\",\"minimum\":1}}}",
                ToolPermission.READ);
    }

    @Override
    public ToolResult<Map<String, Object>> execute(Map<String, Object> input, ToolContext context) {
        if (input == null || input.size() != 1 || !input.containsKey("orderId")) {
            return ToolResult.failure("INVALID_ARGUMENT", "必须提供订单 ID");
        }
        try {
            Long orderId = longValue(input.get("orderId"));
            if (orderId < 1) {
                return ToolResult.failure("INVALID_ARGUMENT", "订单 ID 不合法");
            }
            OrderSummaryDTO order = orderClient.queryMyOrder(orderId);
            if (order == null) {
                return ToolResult.failure("NOT_FOUND", "订单不存在");
            }
            if (!Objects.equals(context.getUserId(), order.getUserId())) {
                return ToolResult.failure("FORBIDDEN", "无权查询该订单");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("orderId", order.getId());
            result.put("totalFee", order.getTotalFee());
            result.put("status", order.getStatus());
            result.put("createTime", order.getCreateTime());
            result.put("payTime", order.getPayTime());
            return ToolResult.success(result);
        } catch (IllegalArgumentException ex) {
            return ToolResult.failure("INVALID_ARGUMENT", "订单 ID 格式不合法");
        } catch (RuntimeException ex) {
            return ToolResult.failure("DOWNSTREAM_ERROR", "订单服务查询失败");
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
