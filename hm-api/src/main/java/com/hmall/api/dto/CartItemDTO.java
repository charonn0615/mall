package com.hmall.api.dto;

import lombok.Data;

/**
 * Agent 展示所需的购物车只读字段。
 */
@Data
public class CartItemDTO {

    private Long itemId;
    private Integer num;
    private String name;
    private Integer price;
    private Integer newPrice;
}
