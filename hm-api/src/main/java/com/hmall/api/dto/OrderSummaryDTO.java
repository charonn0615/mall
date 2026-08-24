package com.hmall.api.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 展示所需的订单只读字段，不暴露归属用户等内部字段。
 */
@Data
public class OrderSummaryDTO {

    private Long id;
    /** 仅供 Agent 服务校验订单归属，不向模型输出。 */
    private Long userId;
    private Integer totalFee;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime payTime;
}
