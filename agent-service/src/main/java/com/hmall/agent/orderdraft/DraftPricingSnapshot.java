package com.hmall.agent.orderdraft;

import java.util.ArrayList;
import java.util.List;

/**
 * 订单草稿中的服务端价格和收货信息快照。
 *
 * <p>快照用于向用户展示“当前看到的下单内容”，不是最终订单事实。
 * 确认时必须重新从商品、库存和用户服务读取并校验；客户端或模型回传的
 * totalFee、unitPrice、stockAtSnapshot 都不能覆盖新的服务端结果。</p>
 *
 * <p>金额沿用现有商城的“整数分”约定，使用 Integer 是为了与现有订单 DTO
 * 保持一致。总金额的乘法在 OrderDraftService 中先提升为 long，防止整数
 * 溢出后把错误金额写入 Redis。</p>
 */
public class DraftPricingSnapshot {

    private List<ItemSnapshot> items = new ArrayList<>();
    private AddressSnapshot address;
    private Integer totalFee;

    public DraftPricingSnapshot() {
        // Jackson 反序列化需要无参构造方法。
    }

    public DraftPricingSnapshot(List<ItemSnapshot> items,
                                AddressSnapshot address,
                                Integer totalFee) {
        this.items = items == null ? new ArrayList<>() : new ArrayList<>(items);
        this.address = address;
        this.totalFee = totalFee;
    }

    public List<ItemSnapshot> getItems() {
        return items;
    }

    public void setItems(List<ItemSnapshot> items) {
        this.items = items == null ? new ArrayList<>() : new ArrayList<>(items);
    }

    public AddressSnapshot getAddress() {
        return address;
    }

    public void setAddress(AddressSnapshot address) {
        this.address = address;
    }

    public Integer getTotalFee() {
        return totalFee;
    }

    public void setTotalFee(Integer totalFee) {
        this.totalFee = totalFee;
    }

    /**
     * 商品明细的服务端快照。
     *
     * <p>stockAtSnapshot 只记录创建草稿时看到的库存，不能作为确认时的
     * 扣库存依据。title 只用于展示，订单服务仍应按 itemId 重新取得名称。</p>
     */
    public static class ItemSnapshot {
        private Long itemId;
        private String title;
        private Integer quantity;
        private Integer unitPrice;
        private Integer stockAtSnapshot;

        public ItemSnapshot() {
            // Jackson 反序列化需要无参构造方法。
        }

        public ItemSnapshot(Long itemId, String title, Integer quantity,
                            Integer unitPrice, Integer stockAtSnapshot) {
            this.itemId = itemId;
            this.title = title;
            this.quantity = quantity;
            this.unitPrice = unitPrice;
            this.stockAtSnapshot = stockAtSnapshot;
        }

        public Long getItemId() { return itemId; }
        public void setItemId(Long itemId) { this.itemId = itemId; }
        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }
        public Integer getQuantity() { return quantity; }
        public void setQuantity(Integer quantity) { this.quantity = quantity; }
        public Integer getUnitPrice() { return unitPrice; }
        public void setUnitPrice(Integer unitPrice) { this.unitPrice = unitPrice; }
        public Integer getStockAtSnapshot() { return stockAtSnapshot; }
        public void setStockAtSnapshot(Integer stockAtSnapshot) {
            this.stockAtSnapshot = stockAtSnapshot;
        }
    }

    /**
     * 地址展示快照。
     *
     * <p>地址数据属于用户敏感信息，只能存放在受保护的 Agent Redis 中，
     * 不能写入普通审计日志。对外响应时还要对 mobile 做脱敏；真正提交时
     * 只把 addressId 交给 user-service/order-service 再次校验归属。</p>
     */
    public static class AddressSnapshot {
        private Long addressId;
        private String province;
        private String city;
        private String town;
        private String mobile;
        private String street;
        private String contact;

        public AddressSnapshot() {
            // Jackson 反序列化需要无参构造方法。
        }

        public AddressSnapshot(Long addressId, String province, String city,
                               String town, String mobile, String street,
                               String contact) {
            this.addressId = addressId;
            this.province = province;
            this.city = city;
            this.town = town;
            this.mobile = mobile;
            this.street = street;
            this.contact = contact;
        }

        public Long getAddressId() { return addressId; }
        public void setAddressId(Long addressId) { this.addressId = addressId; }
        public String getProvince() { return province; }
        public void setProvince(String province) { this.province = province; }
        public String getCity() { return city; }
        public void setCity(String city) { this.city = city; }
        public String getTown() { return town; }
        public void setTown(String town) { this.town = town; }
        public String getMobile() { return mobile; }
        public void setMobile(String mobile) { this.mobile = mobile; }
        public String getStreet() { return street; }
        public void setStreet(String street) { this.street = street; }
        public String getContact() { return contact; }
        public void setContact(String contact) { this.contact = contact; }
    }
}
