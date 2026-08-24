package com.hmall.api.dto;

import lombok.Data;

/**
 * Agent 只读商品搜索条件。
 */
@Data
public class ItemSearchQuery {

    private String key;
    private String category;
    private String brand;
    private Integer minPrice;
    private Integer maxPrice;
    private Integer pageNo = 1;
    private Integer pageSize = 10;
}
