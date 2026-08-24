package com.hmall.agent.conversation;

/**
 * 统一生成 Agent 会话的 Redis Key。
 *
 * <p>会话标识不能直接使用前端传来的 conversationId，因为同一个 ID
 * 可能被不同用户猜到或重复使用。把可信的 userId 放在 Key 中，能够让
 * Redis 层面的数据分区天然带上用户边界；ConversationService 仍会在
 * 业务层同时校验两个参数，形成第二道防线。</p>
 */
public final class ConversationKey {

    private static final String PREFIX = "agent:conversation:";
    private static final int MAX_CONVERSATION_ID_LENGTH = 64;

    private ConversationKey() {
        // 工具类不允许实例化，避免调用方误以为 Key 对象包含可变状态。
    }

    /**
     * 按固定格式生成会话 Key，并拒绝不符合边界的输入。
     *
     * <p>conversationId 只允许字母、数字、点、下划线和短横线，
     * 这样可以避免换行、空格和 Redis Key 分隔符进入日志或运维命令，
     * 也能使 Key 的长度保持可控。</p>
     */
    public static String of(Long userId, String conversationId) {
        if (userId == null || userId <= 0) {
            throw new ConversationException("CONVERSATION_INVALID", "用户身份无效");
        }
        if (conversationId == null || conversationId.trim().isEmpty()
                || conversationId.length() > MAX_CONVERSATION_ID_LENGTH
                || !conversationId.matches("[A-Za-z0-9._-]+")) {
            throw new ConversationException("CONVERSATION_INVALID", "会话标识无效");
        }
        return PREFIX + userId + ":" + conversationId;
    }
}
