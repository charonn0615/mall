package com.hmall.api.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 只读 Feign 契约使用的中立分页响应，不暴露 hm-common 的 MyBatis 类型。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PageDTO<T> {

    private Long total;
    private Long pages;
    private List<T> list = Collections.emptyList();
}
