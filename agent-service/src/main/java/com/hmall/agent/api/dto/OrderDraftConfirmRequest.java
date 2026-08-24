package com.hmall.agent.api.dto;

import lombok.Data;

/**
 * 订单草稿确认请求。
 *
 * <p>confirmation 必须精确等于 CONFIRM；自然语言回复、模型工具调用或
 * 请求体中的金额不能代替这个独立动作。幂等键从 HTTP Header 读取，不放在
 * 该 DTO 中，避免客户端把关键控制字段混在普通 JSON 中。</p>
 */
@Data
public class OrderDraftConfirmRequest {

    private String confirmation;
}
