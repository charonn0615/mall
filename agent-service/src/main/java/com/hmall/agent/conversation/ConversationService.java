package com.hmall.agent.conversation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.model.ChatMessage;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Agent 会话的 Redis 存储边界。
 *
 * <p>这里不把 Redis 对象暴露给编排层，编排层只看到 ChatMessage 列表。
 * 存储层额外记录 timestamp，便于后续审计和排障；ChatMessage 继续保持
 * 模型适配器所需的最小结构。每次保存都会重新设置 24 小时滑动 TTL，
 * 同时只保留最近消息，防止历史内容无限增长并挤占模型上下文。</p>
 */
@Component
public class ConversationService {

    private static final TypeReference<List<StoredMessage>> MESSAGE_LIST_TYPE =
            new TypeReference<List<StoredMessage>>() {
            };

    /** 单条消息上限，防止异常工具返回或恶意输入扩大上下文。 */
    private static final int MAX_MESSAGE_CONTENT_LENGTH = 16 * 1024;

    /** 整个会话 JSON 的额外硬上限，避免配置错误导致 Redis 单值过大。 */
    private static final int MAX_CONVERSATION_JSON_LENGTH = 128 * 1024;

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    private final AgentProperties properties;

    public ConversationService(
            @Qualifier("agentRedisTemplate") RedisTemplate<String, String> redisTemplate,
            ObjectMapper objectMapper,
            AgentProperties properties) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 读取指定用户的指定会话。
     *
     * <p>Key 本身已经包含 userId，但这里仍要求调用者同时传入 userId 和
     * conversationId，并统一经过 ConversationKey 校验。不存在、已过期或
     * 空值按“新会话”处理；Redis 故障和脏数据则返回受控异常，不能静默把
     * 用户误导成没有历史记录。</p>
     */
    public List<ChatMessage> load(Long userId, String conversationId) {
        String key = ConversationKey.of(userId, conversationId);
        final String json;
        try {
            json = redisTemplate.opsForValue().get(key);
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
        if (json == null || json.trim().isEmpty()) {
            return new ArrayList<>();
        }

        try {
            List<StoredMessage> stored = objectMapper.readValue(json, MESSAGE_LIST_TYPE);
            List<ChatMessage> messages = new ArrayList<>();
            if (stored == null) {
                throw new ConversationException("CONVERSATION_CORRUPTED", "会话数据格式无效");
            }
            // 即使 Redis 中存在旧版本或人工写入的超长列表，读取时也只把最近消息交给模型。
            int start = Math.max(0, stored.size() - Math.max(1, properties.getMaxMessages()));
            for (int index = start; index < stored.size(); index++) {
                StoredMessage item = stored.get(index);
                if (item == null || !hasText(item.role) || item.content == null) {
                    throw new ConversationException("CONVERSATION_CORRUPTED", "会话数据格式无效");
                }
                ChatMessage message = new ChatMessage(item.role, item.content, item.toolName);
                // 读取路径也要执行长度校验，防止历史脏数据绕过 save 直接消耗模型上下文。
                validateMessage(message);
                messages.add(message);
            }
            return messages;
        } catch (ConversationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ConversationException("CONVERSATION_CORRUPTED", "会话数据无法读取", ex);
        }
    }

    /**
     * 保存会话的最新快照，并刷新 TTL。
     *
     * <p>调用方可以传入超过 20 条消息，因为编排循环在一次请求中可能
     * 产生多条工具消息；这里统一从尾部截取最近消息，保证“最近发生的
     * 上下文”优先保留。空列表不用于清除会话，避免误操作把有效历史
     * 当成空数据写回 Redis；需要清理时应由专门的删除能力另行评审。</p>
     */
    public void save(Long userId, String conversationId, List<ChatMessage> messages) {
        String key = ConversationKey.of(userId, conversationId);
        if (messages == null || messages.isEmpty()) {
            throw new ConversationException("CONVERSATION_EMPTY", "不能保存空会话");
        }

        List<ChatMessage> recentMessages = recentMessages(messages);
        List<StoredMessage> stored = new ArrayList<>();
        for (ChatMessage message : recentMessages) {
            validateMessage(message);
            stored.add(new StoredMessage(message.getRole(), message.getContent(),
                    message.getToolName(), Instant.now().toEpochMilli()));
        }

        try {
            String json = objectMapper.writeValueAsString(stored);
            if (json.length() > MAX_CONVERSATION_JSON_LENGTH) {
                throw new ConversationException("CONVERSATION_TOO_LARGE", "会话内容超过存储上限");
            }
            // 每次成功保存都刷新 TTL，形成“最后一次活动后 24 小时过期”。
            redisTemplate.opsForValue().set(key, json,
                    Math.max(1, properties.getConversationTtlSeconds()), TimeUnit.SECONDS);
        } catch (ConversationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        } catch (Exception ex) {
            throw new ConversationException("CONVERSATION_SERIALIZATION_ERROR",
                    "会话内容无法保存", ex);
        }
    }

    /** 截取尾部消息，确保工具调用产生的最新结果不会被旧历史挤掉。 */
    private List<ChatMessage> recentMessages(List<ChatMessage> messages) {
        int maxMessages = Math.max(1, properties.getMaxMessages());
        if (messages.size() <= maxMessages) {
            return new ArrayList<>(messages);
        }
        return new ArrayList<>(messages.subList(messages.size() - maxMessages, messages.size()));
    }

    /** 在序列化前检查消息内容，避免超长文本进入 Redis 和下一轮模型上下文。 */
    private void validateMessage(ChatMessage message) {
        if (message == null || !hasText(message.getRole()) || message.getContent() == null) {
            throw new ConversationException("CONVERSATION_INVALID", "消息格式无效");
        }
        if (message.getContent().length() > MAX_MESSAGE_CONTENT_LENGTH) {
            throw new ConversationException("CONVERSATION_TOO_LARGE", "单条消息超过长度上限");
        }
    }

    private ConversationException unavailable(RuntimeException cause) {
        return new ConversationException("CONVERSATION_UNAVAILABLE", "会话存储暂时不可用", cause);
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    /**
     * Redis 中的稳定存储格式。
     *
     * <p>使用普通 Java Bean 而不是直接序列化 ChatMessage，是因为 ChatMessage
     * 面向模型且没有时间字段。timestamp 采用毫秒值，既便于跨语言读取，
     * 也避免 Java 时间类型在不同 Jackson 配置下产生不一致格式。</p>
     */
    public static final class StoredMessage {
        private String role;
        private String content;
        private String toolName;
        private long timestamp;

        public StoredMessage() {
            // Jackson 反序列化需要无参构造方法。
        }

        public StoredMessage(String role, String content, String toolName, long timestamp) {
            this.role = role;
            this.content = content;
            this.toolName = toolName;
            this.timestamp = timestamp;
        }

        public String getRole() { return role; }
        public void setRole(String role) { this.role = role; }
        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public String getToolName() { return toolName; }
        public void setToolName(String toolName) { this.toolName = toolName; }
        public long getTimestamp() { return timestamp; }
        public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
    }
}
