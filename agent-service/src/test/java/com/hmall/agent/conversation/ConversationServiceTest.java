package com.hmall.agent.conversation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.model.ChatMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话存储边界测试。
 *
 * <p>测试使用 Mockito 模拟 Redis，不需要真实 Redis 进程；重点验证生成
 * 的 Key、用户隔离、TTL、消息裁剪和超长输入保护。这些约束属于 Agent
 * 的安全边界，因此不依赖模型或下游微服务即可回归。</p>
 */
class ConversationServiceTest {

    private RedisTemplate<String, String> redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private ConversationService service;

    @BeforeEach
    void setUp() {
        redisTemplate = mock(RedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new ConversationService(redisTemplate, new ObjectMapper(), properties());
    }

    @Test
    void userAndConversationIdAreBothPartOfRedisKey() throws Exception {
        String userBKey = ConversationKey.of(2L, "shared");
        when(valueOperations.get(userBKey)).thenReturn(
                new ObjectMapper().writeValueAsString(singleStoredMessage("B")));

        List<ChatMessage> userAResult = service.load(1L, "shared");

        assertThat(userAResult).isEmpty();
        verify(valueOperations).get("agent:conversation:1:shared");
        verify(valueOperations, never()).get(userBKey);
    }

    @Test
    void missingOrExpiredRedisValueStartsEmptyConversation() {
        when(valueOperations.get("agent:conversation:7:expired")).thenReturn(null);

        assertThat(service.load(7L, "expired")).isEmpty();
    }

    @Test
    void saveKeepsRecentTwentyMessagesAndStoresTimestamp() throws Exception {
        List<ChatMessage> messages = new ArrayList<>();
        for (int index = 1; index <= 25; index++) {
            messages.add(ChatMessage.user("message-" + index));
        }

        service.save(42L, "trim-test", messages);

        org.mockito.ArgumentCaptor<String> jsonCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(org.mockito.ArgumentMatchers.eq("agent:conversation:42:trim-test"),
                jsonCaptor.capture(), org.mockito.ArgumentMatchers.eq(86400L),
                org.mockito.ArgumentMatchers.eq(TimeUnit.SECONDS));
        List<ConversationService.StoredMessage> stored = new ObjectMapper().readValue(
                jsonCaptor.getValue(), new TypeReference<List<ConversationService.StoredMessage>>() {
                });
        assertThat(stored).hasSize(20);
        assertThat(stored.get(0).getContent()).isEqualTo("message-6");
        assertThat(stored.get(19).getContent()).isEqualTo("message-25");
        assertThat(stored.get(19).getTimestamp()).isPositive();
    }

    @Test
    void oversizedMessageReturnsControlledErrorBeforeRedisWrite() {
        String oversized = new String(new char[16 * 1024 + 1]).replace('\0', 'x');

        assertThatThrownBy(() -> service.save(42L, "too-large",
                java.util.Collections.singletonList(ChatMessage.user(oversized))))
                .isInstanceOf(ConversationException.class)
                .hasMessage("单条消息超过长度上限");
        verify(valueOperations, never()).set(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(TimeUnit.class));
    }

    @Test
    void invalidConversationIdIsRejectedBeforeRedisAccess() {
        assertThatThrownBy(() -> service.load(42L, "contains space"))
                .isInstanceOf(ConversationException.class)
                .extracting("errorCode")
                .isEqualTo("CONVERSATION_INVALID");
        verify(redisTemplate, never()).opsForValue();
    }

    private AgentProperties properties() {
        AgentProperties properties = new AgentProperties();
        properties.setConversationTtlSeconds(86400);
        properties.setMaxMessages(20);
        return properties;
    }

    private List<ConversationService.StoredMessage> singleStoredMessage(String content) {
        return java.util.Collections.singletonList(
                new ConversationService.StoredMessage("user", content, null, 1L));
    }
}
