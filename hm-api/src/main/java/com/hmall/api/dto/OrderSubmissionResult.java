package com.hmall.api.dto;

import lombok.Data;

/**
 * order-service 返回给确认式 Agent 流程的结果。
 *
 * <p>status 表示订单提交结果，paymentStatus 表示支付仍处于哪一阶段；
 * 成功提交后的 paymentStatus 必须是 UNPAID。Agent 不能把该结果改写成
 * PAYMENT_SUCCESS，也不能根据订单 ID 主动调用支付扣款。</p>
 */
@Data
public class OrderSubmissionResult {

    private Long orderId;
    private String status;
    private String paymentStatus;
}
