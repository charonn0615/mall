package com.hmall.agent.api.dto;

import com.hmall.agent.orderdraft.DraftPricingSnapshot;
import com.hmall.agent.orderdraft.OrderDraft;
import lombok.Data;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 面向用户展示的订单草稿响应。
 *
 * <p>fromDraft 只复制已经通过服务端校验的字段。它不直接返回 Redis
 * payload、版本、快照哈希或内部用户 ID；mobile 对外脱敏，避免把草稿
 * 存储结构和完整个人信息暴露给浏览器。</p>
 */
@Data
public class OrderDraftResponse {

    private String draftId;
    private String conversationId;
    private String status;
    private Instant expiresAt;
    private List<ItemView> items = new ArrayList<>();
    private AddressView address;
    private Integer totalFee;
    private String paymentStatus;
    private String traceId;

    /** 将内部草稿转换成不会泄露内部字段的 HTTP 响应。 */
    public static OrderDraftResponse fromDraft(OrderDraft draft, String traceId) {
        OrderDraftResponse response = new OrderDraftResponse();
        response.draftId = draft.getDraftId();
        response.conversationId = draft.getConversationId();
        response.status = draft.getStatus().name();
        response.expiresAt = draft.getExpiresAt();
        response.totalFee = draft.getPricingSnapshot().getTotalFee();
        response.paymentStatus = "SUBMITTED".equals(response.status) ? "UNPAID" : "NOT_STARTED";
        response.traceId = traceId;

        for (DraftPricingSnapshot.ItemSnapshot item : draft.getPricingSnapshot().getItems()) {
            response.items.add(new ItemView(item.getItemId(), item.getTitle(),
                    item.getQuantity(), item.getUnitPrice()));
        }
        DraftPricingSnapshot.AddressSnapshot address = draft.getPricingSnapshot().getAddress();
        response.address = new AddressView(address.getAddressId(), address.getProvince(),
                address.getCity(), address.getTown(), maskMobile(address.getMobile()),
                address.getStreet(), address.getContact());
        return response;
    }

    /** 只保留手机号首三位和末四位，避免完整手机号进入 HTTP 响应。 */
    private static String maskMobile(String mobile) {
        if (mobile == null || mobile.length() < 7) {
            return mobile == null ? null : "***";
        }
        return mobile.substring(0, 3) + "****" + mobile.substring(mobile.length() - 4);
    }

    @Data
    public static class ItemView {
        private Long itemId;
        private String title;
        private Integer quantity;
        private Integer unitPrice;

        public ItemView() {
            // Jackson 反序列化需要无参构造方法。
        }

        public ItemView(Long itemId, String title, Integer quantity, Integer unitPrice) {
            this.itemId = itemId;
            this.title = title;
            this.quantity = quantity;
            this.unitPrice = unitPrice;
        }
    }

    @Data
    public static class AddressView {
        private Long addressId;
        private String province;
        private String city;
        private String town;
        private String mobile;
        private String street;
        private String contact;

        public AddressView() {
            // Jackson 反序列化需要无参构造方法。
        }

        public AddressView(Long addressId, String province, String city, String town,
                           String mobile, String street, String contact) {
            this.addressId = addressId;
            this.province = province;
            this.city = city;
            this.town = town;
            this.mobile = mobile;
            this.street = street;
            this.contact = contact;
        }
    }
}
