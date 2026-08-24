package com.hmall.agent.api.dto;

import lombok.Data;

import java.util.List;

/**
 * 创建订单草稿的用户请求。
 *
 * <p>请求只表达“从当前购物车选择哪些商品”和“使用哪个地址”，不允许
 * 携带数量、价格、总金额、库存或 userId。数量来自当前用户购物车，金额
 * 和库存来自商品服务，身份来自 UserContext。</p>
 */
@Data
public class OrderDraftCreateRequest {

    private String conversationId;
    private String source;
    private List<Long> itemIds;
    private Long addressId;
    private Integer paymentType;
}
