package com.hmall.agent.orderdraft;

/**
 * 统一生成订单草稿及其确认锁的 Redis Key。
 *
 * <p>Key 同时包含可信 userId 和不透明 draftId。即使攻击者猜到了 draftId，
 * 也无法通过另一个用户的 Key 读到草稿；业务层还会校验 JSON 中的 userId，
 * 因此不会只依赖 Redis Key 这一层隔离。</p>
 */
public final class OrderDraftKey {

    private static final String DRAFT_PREFIX = "agent:order-draft:";
    private static final String LOCK_PREFIX = "agent:order-draft:lock:";
    private static final int MAX_DRAFT_ID_LENGTH = 80;

    private OrderDraftKey() {
        // 工具类不保存实例状态，禁止无意义的构造。
    }

    /**
     * 生成草稿主体 Key。
     *
     * <p>只允许内部生成的字母、数字、点、下划线和短横线组成 draftId，
     * 避免换行、空格或冒号改变 Key 层级，也避免把任意字符串写入 Redis。</p>
     */
    public static String of(Long userId, String draftId) {
        validateUserId(userId);
        validateDraftId(draftId);
        return DRAFT_PREFIX + userId + ":" + draftId;
    }

    /** 生成确认期间的互斥锁 Key，锁与草稿主体使用不同命名空间。 */
    public static String lockOf(Long userId, String draftId) {
        validateUserId(userId);
        validateDraftId(draftId);
        return LOCK_PREFIX + userId + ":" + draftId;
    }

    /** 生成用于区分“刚过期草稿”和“从未存在草稿”的短期标记 Key。 */
    public static String expiryMarkerOf(Long userId, String draftId) {
        return of(userId, draftId) + ":expiry-marker";
    }

    private static void validateUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw new OrderDraftException("DRAFT_INVALID", "用户身份无效");
        }
    }

    private static void validateDraftId(String draftId) {
        if (draftId == null || draftId.trim().isEmpty()
                || draftId.length() > MAX_DRAFT_ID_LENGTH
                || !draftId.matches("[A-Za-z0-9._-]+")) {
            throw new OrderDraftException("DRAFT_INVALID", "草稿标识无效");
        }
    }
}
