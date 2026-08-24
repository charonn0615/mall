package com.hmall.api.dto;

import lombok.Data;

/**
 * 跨服务传输的收货地址只读 DTO。
 *
 * <p>该类只描述 user-service 对外返回的地址快照，不是 Agent 的数据库
 * 实体。地址 ID 归属必须由 user-service 按当前登录用户校验，Agent 不能
 * 通过构造 DTO 或请求参数自行证明地址属于某个用户。</p>
 */
@Data
public class AddressDTO {

    private Long id;
    private String province;
    private String city;
    private String town;
    private String mobile;
    private String street;
    private String contact;
    private Integer isDefault;
    private String notes;
}
