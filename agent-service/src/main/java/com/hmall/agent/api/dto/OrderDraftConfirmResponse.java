package com.hmall.agent.api.dto;

import lombok.Data;

/**
 * 确认接口的最小结果。
 *
 * <p>成功时明确返回 SUBMITTED/UNPAID，提醒前端下一步仍是独立支付流程；
 * response 不提供任何“已扣款”或“支付成功”字段。</p>
 */
@Data
public class OrderDraftConfirmResponse {

    private String draftId;
    private String status;
    private Long orderId;
    private String paymentStatus;
    private String traceId;
}
