package com.hmall.api.client;

import com.hmall.api.dto.OrderSummaryDTO;
import com.hmall.api.dto.OrderSubmissionCommand;
import com.hmall.api.dto.OrderSubmissionResult;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PutMapping;

@FeignClient(name = "order-service")
public interface OrderClient {
    @GetMapping("/orders/{id}")
    OrderSummaryDTO queryMyOrder(@PathVariable("id") Long orderId);

    /**
     * 调用 order-service 的专用确认提交接口。
     *
     * <p>这是 Agent 第二阶段唯一允许使用的订单写契约。调用方必须显式
     * 传递 Idempotency-Key；该方法不复用下面代表“支付成功”的 PUT 方法，
     * 也不提供余额扣减或库存恢复方法。</p>
     */
    @PostMapping("/orders/confirmed-submissions")
    OrderSubmissionResult submitConfirmedOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody OrderSubmissionCommand command);

    /** 现有支付回调使用的接口，Agent 确认流程禁止调用。 */
    @PutMapping("/orders/{orderId}")
    void markOrderPaySuccess(@PathVariable("orderId") Long orderId);
}
