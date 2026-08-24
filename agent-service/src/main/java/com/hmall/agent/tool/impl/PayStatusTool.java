package com.hmall.agent.tool.impl;

import com.hmall.agent.tool.AgentTool;
import com.hmall.agent.tool.ToolContext;
import com.hmall.agent.tool.ToolDefinition;
import com.hmall.agent.tool.ToolPermission;
import com.hmall.agent.tool.ToolResult;
import com.hmall.api.client.PayClient;
import com.hmall.api.dto.PayOrderDTO;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 支付状态只读工具，禁止把支付凭据、二维码或扩展字段返回给模型。 */
@Component
public class PayStatusTool implements AgentTool<Map<String, Object>, Map<String, Object>> {

    private final PayClient payClient;

    public PayStatusTool(PayClient payClient) {
        this.payClient = payClient;
    }

    @Override
    public ToolDefinition definition() {
        return new ToolDefinition(
                "queryPayStatus",
                "查询当前登录用户订单的支付状态，不执行扣款或退款",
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
            PayOrderDTO payOrder = payClient.queryPayOrderByBizOrderNo(orderId);
            if (payOrder == null) {
                return ToolResult.failure("NOT_FOUND", "支付记录不存在");
            }
            if (!Objects.equals(context.getUserId(), payOrder.getBizUserId())) {
                return ToolResult.failure("FORBIDDEN", "无权查询该支付记录");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("orderId", payOrder.getBizOrderNo());
            result.put("status", payOrder.getStatus());
            result.put("amount", payOrder.getAmount());
            result.put("paySuccessTime", payOrder.getPaySuccessTime());
            return ToolResult.success(result);
        } catch (IllegalArgumentException ex) {
            return ToolResult.failure("INVALID_ARGUMENT", "订单 ID 格式不合法");
        } catch (RuntimeException ex) {
            return ToolResult.failure("DOWNSTREAM_ERROR", "支付服务查询失败");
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
