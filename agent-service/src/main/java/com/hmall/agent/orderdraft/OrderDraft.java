package com.hmall.agent.orderdraft;

import java.time.Instant;

/**
 * Agent 订单草稿的持久化模型。
 *
 * <p>该对象是 Redis 中的短生命周期快照，不是 order-service 的 Order PO。
 * 两者必须分离，避免 Agent 误把草稿字段当成数据库事实，也避免 Agent
 * 模块依赖交易服务的内部持久化结构。</p>
 */
public class OrderDraft {

    private String draftId;
    private Long userId;
    private String conversationId;
    private String source;
    private OrderDraftStatus status;
    private DraftPricingSnapshot pricingSnapshot;
    private Integer paymentType;
    private Instant createdAt;
    private Instant expiresAt;
    private long version;
    private String snapshotHash;
    /** 已提交草稿绑定的幂等键摘要，只用于安全重放校验。 */
    private String idempotencyKeyHash;

    public OrderDraft() {
        // Jackson 反序列化需要无参构造方法。
    }

    /** 判断 Redis key 尚未自然过期但草稿业务时间已经到期的情况。 */
    public boolean isExpired(Instant now) {
        return expiresAt == null || now == null || !now.isBefore(expiresAt);
    }

    public String getDraftId() { return draftId; }
    public void setDraftId(String draftId) { this.draftId = draftId; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public OrderDraftStatus getStatus() { return status; }
    public void setStatus(OrderDraftStatus status) { this.status = status; }
    public DraftPricingSnapshot getPricingSnapshot() { return pricingSnapshot; }
    public void setPricingSnapshot(DraftPricingSnapshot pricingSnapshot) {
        this.pricingSnapshot = pricingSnapshot;
    }
    public Integer getPaymentType() { return paymentType; }
    public void setPaymentType(Integer paymentType) { this.paymentType = paymentType; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
    public String getSnapshotHash() { return snapshotHash; }
    public void setSnapshotHash(String snapshotHash) { this.snapshotHash = snapshotHash; }
    public String getIdempotencyKeyHash() { return idempotencyKeyHash; }
    public void setIdempotencyKeyHash(String idempotencyKeyHash) {
        this.idempotencyKeyHash = idempotencyKeyHash;
    }
}
