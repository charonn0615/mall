package com.hmall.agent.orderdraft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hmall.agent.config.AgentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 订单草稿 Redis 领域服务单元测试。
 *
 * <p>与 ConversationServiceTest 相同，使用 Mockito 模拟 Redis，不需要真实
 * Redis 进程。重点验证用户隔离、TTL、状态冲突、并发确认（Lua 脚本返回
 * 码映射）和数据不可篡改（payload 与 key 元数据一致性）这些安全边界。</p>
 */
class OrderDraftServiceTest {

    private static final long USER_ID = 1L;

    private RedisTemplate<String, String> redisTemplate;
    private HashOperations<String, Object, Object> hashOperations;
    private ValueOperations<String, String> valueOperations;
    private ObjectMapper objectMapper;
    private AgentProperties properties;
    private OrderDraftService service;

    @BeforeEach
    void setUp() {
        redisTemplate = mock(RedisTemplate.class);
        hashOperations = mock(HashOperations.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        objectMapper = mapper();
        properties = properties();
        service = new OrderDraftService(redisTemplate, objectMapper, properties);
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    @Test
    void createPersistsWaitingConfirmDraftWithTtlAndSnapshotHash() {
        DraftPricingSnapshot snapshot = snapshot();

        OrderDraft draft = service.create(USER_ID, "conv-1", "CART", snapshot, 2);

        assertThat(draft.getDraftId()).startsWith("d_");
        assertThat(draft.getUserId()).isEqualTo(USER_ID);
        assertThat(draft.getStatus()).isEqualTo(OrderDraftStatus.WAITING_CONFIRM);
        assertThat(draft.getVersion()).isEqualTo(1L);
        assertThat(draft.getSnapshotHash()).matches("[0-9a-f]{64}");
        assertThat(draft.getExpiresAt()).isAfter(Instant.now());

        String key = OrderDraftKey.of(USER_ID, draft.getDraftId());
        verify(hashOperations).putAll(eq(key), anyMap());
        verify(redisTemplate).expire(eq(key), eq(1800L), eq(TimeUnit.SECONDS));

        ArgumentCaptor<Map> storedCaptor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq(key), storedCaptor.capture());
        Map<String, String> stored = storedCaptor.getValue();
        assertThat(stored)
                .containsEntry("status", "WAITING_CONFIRM")
                .containsEntry("version", "1");
        assertThat(stored.get("payload")).contains("\"status\":\"WAITING_CONFIRM\"");
    }

    @Test
    void createRejectsInvalidIdentityAndSourceBeforeRedisWrite() {
        DraftPricingSnapshot snapshot = snapshot();

        assertDraftInvalid(() -> service.create(0L, "conv-1", "CART", snapshot, 2));
        assertDraftInvalid(() -> service.create(USER_ID, "bad conv", "CART", snapshot, 2));
        assertDraftInvalid(() -> service.create(USER_ID, "conv-1", "CHAT", snapshot, 2));
        assertDraftInvalid(() -> service.create(USER_ID, "conv-1", "CART", snapshot, 0));

        verify(hashOperations, never()).putAll(anyString(), anyMap());
    }

    @Test
    void createRejectsInvalidSnapshotContents() {
        DraftPricingSnapshot snapshot = snapshot();

        // totalFee 与明细乘积不一致。
        DraftPricingSnapshot wrongTotal = new DraftPricingSnapshot(
                snapshot.getItems(), snapshot.getAddress(), 1);
        assertThatThrownBy(() -> service.create(USER_ID, "conv-1", "CART", wrongTotal, 2))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("PRICE_CHANGED");

        // 库存不足（数量在业务上限内，仅超过快照库存）。
        DraftPricingSnapshot lowStock = new DraftPricingSnapshot(
                List.of(new DraftPricingSnapshot.ItemSnapshot(7L, "耳机", 50, 9900, 10)),
                snapshot.getAddress(), 495000);
        assertThatThrownBy(() -> service.create(USER_ID, "conv-1", "CART", lowStock, 2))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("STOCK_CHANGED");

        // 重复商品 ID。
        DraftPricingSnapshot duplicateItems = new DraftPricingSnapshot(
                Arrays.asList(
                        new DraftPricingSnapshot.ItemSnapshot(7L, "耳机", 1, 9900, 100),
                        new DraftPricingSnapshot.ItemSnapshot(7L, "耳机", 1, 9900, 100)),
                snapshot.getAddress(), 19800);
        assertDraftInvalid(() -> service.create(USER_ID, "conv-1", "CART", duplicateItems, 2));

        verify(hashOperations, never()).putAll(anyString(), anyMap());
    }

    // ------------------------------------------------------------------
    // get / 用户隔离 / 数据完整性
    // ------------------------------------------------------------------

    @Test
    void getReturnsOnlyDraftsUnderTheCallingUsersKey() {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));

        OrderDraft loaded = service.get(USER_ID, draft.getDraftId());

        assertThat(loaded.getDraftId()).isEqualTo(draft.getDraftId());
        assertThat(loaded.getUserId()).isEqualTo(USER_ID);

        // 其他用户使用相同 draftId 访问不同 key，必须视为不存在。
        assertThatThrownBy(() -> service.get(2L, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_NOT_FOUND");
        verify(hashOperations).entries(OrderDraftKey.of(2L, draft.getDraftId()));
    }

    @Test
    void getRejectsPayloadWhoseUserIdDoesNotMatchKey() {
        OrderDraft draft = createStoredDraft();
        draft.setUserId(99L);
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));

        assertThatThrownBy(() -> service.get(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_CORRUPTED");
    }

    @Test
    void getRejectsPayloadThatDisagreesWithHashMetadata() {
        OrderDraft draft = createStoredDraft();
        Map<Object, Object> fields = fieldsOf(draft);
        fields.put("status", "SUBMITTED");

        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fields);

        assertThatThrownBy(() -> service.get(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_CORRUPTED");
    }

    @Test
    void getMapsMissingDraftWithRecentExpiryMarkerToExpired() {
        OrderDraft draft = createStoredDraft();
        String key = OrderDraftKey.of(USER_ID, draft.getDraftId());
        String expiryMarkerKey = OrderDraftKey.expiryMarkerOf(USER_ID, draft.getDraftId());
        when(hashOperations.entries(key)).thenReturn(Map.of());
        when(redisTemplate.hasKey(expiryMarkerKey)).thenReturn(true);

        assertThatThrownBy(() -> service.get(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_EXPIRED");
    }

    @Test
    void getRejectsExpiredDraftEvenIfRedisKeyStillExists() {
        OrderDraft draft = createStoredDraft();
        draft.setExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));

        assertThatThrownBy(() -> service.get(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_EXPIRED");
    }

    @Test
    void getMapsRedisFailureToControlledUnavailableError() {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(anyString()))
                .thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> service.get(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_UNAVAILABLE");
    }

    // ------------------------------------------------------------------
    // ensureSnapshotUnchanged
    // ------------------------------------------------------------------

    @Test
    void ensureSnapshotUnchangedAcceptsSameSnapshotAndRejectsAnyChange() {
        DraftPricingSnapshot snapshot = snapshot();
        OrderDraft draft = createStoredDraft();

        service.ensureSnapshotUnchanged(draft, snapshot);

        DraftPricingSnapshot changed = new DraftPricingSnapshot(
                List.of(new DraftPricingSnapshot.ItemSnapshot(7L, "耳机", 2, 10000, 100)),
                snapshot.getAddress(), 20000);
        assertThatThrownBy(() -> service.ensureSnapshotUnchanged(draft, changed))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("PRICE_CHANGED");

        assertThatThrownBy(() -> service.ensureSnapshotUnchanged(null, snapshot))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    // ------------------------------------------------------------------
    // acquireConfirmationLease / 并发
    // ------------------------------------------------------------------

    @Test
    void acquireLeaseRequiresWaitingConfirmState() {
        OrderDraft draft = createStoredDraft();
        draft.setStatus(OrderDraftStatus.SUBMITTED);
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));

        assertThatThrownBy(() -> service.acquireConfirmationLease(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID_STATE");
        verify(valueOperations, never()).setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class));
    }

    @Test
    void acquireLeaseRejectsConcurrentLockHolder() {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(false);

        assertThatThrownBy(() -> service.acquireConfirmationLease(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_CONCURRENT");
    }

    @Test
    void acquireLeaseRejectsStateChangeAfterLockAndReleasesOwnedLock() {
        OrderDraft draft = createStoredDraft();
        OrderDraft changed = createStoredDraft();
        // 复用同一 draftId：payload 的身份字段必须与 key 一致，否则会先命中
        // DRAFT_CORRUPTED；这里只改版本号来模拟“加锁后状态被其他请求推进”。
        changed.setDraftId(draft.getDraftId());
        changed.setVersion(2L);
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft), fieldsOf(changed));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);

        assertThatThrownBy(() -> service.acquireConfirmationLease(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_CONCURRENT");
        // 失败路径会释放两次：条件不满足时显式 release，随后抛出的
        // OrderDraftException（RuntimeException）又被 catch 兜底再 release 一次；
        // 释放脚本带 token 校验且幂等，第二次返回 0 无害。
        verify(redisTemplate, times(2)).execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any());
    }

    @Test
    void acquireLeaseSucceedsForWaitingDraft() {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);

        OrderDraftService.ConfirmationLease lease =
                service.acquireConfirmationLease(USER_ID, draft.getDraftId());

        assertThat(lease.getUserId()).isEqualTo(USER_ID);
        assertThat(lease.getDraftId()).isEqualTo(draft.getDraftId());
        assertThat(lease.getVersion()).isEqualTo(1L);
        assertThat(lease.getToken()).isNotBlank();
        verify(valueOperations).setIfAbsent(eq(OrderDraftKey.lockOf(USER_ID, draft.getDraftId())),
                anyString(), eq(120L), eq(TimeUnit.SECONDS));
    }

    // ------------------------------------------------------------------
    // markSubmitted / Lua 原子提交
    // ------------------------------------------------------------------

    @Test
    void markSubmittedAtomicallyAdvancesDraftToSubmitted() {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);
        // Mockito 4.x 对 varargs 按展开后的元素逐个匹配，因此每个参数位置
        // 各需要一个 matcher（token、旧版本、新版本、payload 共 4 个 vararg）。
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any(), any(), any(), any()))
                .thenReturn("1");

        OrderDraftService.ConfirmationLease lease =
                service.acquireConfirmationLease(USER_ID, draft.getDraftId());
        OrderDraft submitted = service.markSubmitted(lease);

        assertThat(submitted.getStatus()).isEqualTo(OrderDraftStatus.SUBMITTED);
        assertThat(submitted.getVersion()).isEqualTo(2L);

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object> tokenCaptor = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> oldVersionCaptor = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> newVersionCaptor = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(redisTemplate).execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), keysCaptor.capture(), tokenCaptor.capture(),
                oldVersionCaptor.capture(), newVersionCaptor.capture(), payloadCaptor.capture());
        assertThat(keysCaptor.getValue())
                .containsExactly(OrderDraftKey.of(USER_ID, draft.getDraftId()),
                        OrderDraftKey.lockOf(USER_ID, draft.getDraftId()));
        assertThat(tokenCaptor.getValue()).isEqualTo(lease.getToken());
        assertThat(oldVersionCaptor.getValue()).isEqualTo("1");
        assertThat(newVersionCaptor.getValue()).isEqualTo("2");
        assertThat((String) payloadCaptor.getValue()).contains("\"status\":\"SUBMITTED\"");
    }

    @Test
    void markSubmittedRejectsNullLease() {
        assertThatThrownBy(() -> service.markSubmitted(null))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void markSubmittedMapsLuaFailureCodesToControlledErrors() {
        assertLuaFailure("-1", "DRAFT_CONCURRENT");
        assertLuaFailure("-2", "DRAFT_INVALID_STATE");
        assertLuaFailure("-3", "DRAFT_CONCURRENT");
    }

    @Test
    void markSubmittedRejectsVersionChangeDetectedBeforeScript() {
        OrderDraft draft = createStoredDraft();
        OrderDraft changed = createStoredDraft();
        changed.setDraftId(draft.getDraftId());
        changed.setVersion(3L);
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft), fieldsOf(draft), fieldsOf(changed));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);

        OrderDraftService.ConfirmationLease lease =
                service.acquireConfirmationLease(USER_ID, draft.getDraftId());

        assertThatThrownBy(() -> service.markSubmitted(lease))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_CONCURRENT");
        verify(redisTemplate, never()).execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any(), any(), any(), any());
    }

    // ------------------------------------------------------------------
    // cancel
    // ------------------------------------------------------------------

    @Test
    void cancelMovesWaitingDraftToCancelledWithNextVersion() {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);
        // 取消流程只释放租约（execute 的 varargs 只有 token 一个元素）。
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any())).thenReturn("1");

        OrderDraft cancelled = service.cancel(USER_ID, draft.getDraftId());

        assertThat(cancelled.getStatus()).isEqualTo(OrderDraftStatus.CANCELLED);
        assertThat(cancelled.getVersion()).isEqualTo(2L);
        ArgumentCaptor<Map> storedCaptor = ArgumentCaptor.forClass(Map.class);
        // create 与 cancel 各写一次 Redis Hash，共 2 次；最后一次是取消后的状态。
        verify(hashOperations, times(2)).putAll(eq(OrderDraftKey.of(USER_ID, draft.getDraftId())),
                storedCaptor.capture());
        assertThat(storedCaptor.getValue())
                .containsEntry("status", "CANCELLED")
                .containsEntry("version", "2");
        // finally 中释放本次取消租约。
        verify(redisTemplate).execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any());
    }

    @Test
    void cancelRejectsAlreadySubmittedDraft() {
        OrderDraft draft = createStoredDraft();
        draft.setStatus(OrderDraftStatus.SUBMITTED);
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));

        assertThatThrownBy(() -> service.cancel(USER_ID, draft.getDraftId()))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID_STATE");
    }

    // ------------------------------------------------------------------
    // releaseConfirmationLease
    // ------------------------------------------------------------------

    @Test
    void releaseLeaseIgnoresEmptyTokenAndOnlyDeletesOwnedLock() {
        service.releaseConfirmationLease(USER_ID, "d_x", null);
        service.releaseConfirmationLease(USER_ID, "d_x", "  ");

        verify(redisTemplate, never()).execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any());

        service.releaseConfirmationLease(USER_ID, "d_x", "token-1");
        verify(redisTemplate).execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), eq(List.of(OrderDraftKey.lockOf(USER_ID, "d_x"))),
                any());
    }

    // ------------------------------------------------------------------
    // 配置边界
    // ------------------------------------------------------------------

    @Test
    void invalidConfigurationIsRejectedAtStartup() {
        AgentProperties tooShortTtl = properties();
        tooShortTtl.setOrderDraftTtlSeconds(30);
        assertThatThrownBy(() -> new OrderDraftService(redisTemplate, objectMapper, tooShortTtl))
                .isInstanceOf(IllegalArgumentException.class);

        AgentProperties tooShortLock = properties();
        tooShortLock.setOrderDraftConfirmationLockSeconds(2);
        assertThatThrownBy(() -> new OrderDraftService(redisTemplate, objectMapper, tooShortLock))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertLuaFailure(String scriptResult, String expectedErrorCode) {
        OrderDraft draft = createStoredDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any(), any(), any(), any()))
                .thenReturn(scriptResult);

        OrderDraftService.ConfirmationLease lease =
                service.acquireConfirmationLease(USER_ID, draft.getDraftId());
        assertThatThrownBy(() -> service.markSubmitted(lease))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo(expectedErrorCode);
    }

    private void assertDraftInvalid(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    /** 通过真实 create 路径生成一个已写入（模拟）Redis 的草稿。 */
    private OrderDraft createStoredDraft() {
        return service.create(USER_ID, "conv-1", "CART", snapshot(), 2);
    }

    private Map<Object, Object> fieldsOf(OrderDraft draft) {
        Map<Object, Object> fields = new HashMap<>();
        fields.put("payload", serialize(draft));
        fields.put("status", draft.getStatus().name());
        fields.put("version", String.valueOf(draft.getVersion()));
        fields.put("expiresAt", String.valueOf(draft.getExpiresAt().toEpochMilli()));
        return fields;
    }

    private String serialize(OrderDraft draft) {
        try {
            return objectMapper.writeValueAsString(draft);
        } catch (Exception ex) {
            throw new IllegalStateException("测试序列化失败", ex);
        }
    }

    private DraftPricingSnapshot snapshot() {
        return new DraftPricingSnapshot(
                List.of(new DraftPricingSnapshot.ItemSnapshot(7L, "耳机", 2, 9900, 100)),
                new DraftPricingSnapshot.AddressSnapshot(5L, "北京", "北京", "朝阳",
                        "13800000000", "某街 1 号", "张三"),
                19800);
    }

    private AgentProperties properties() {
        AgentProperties properties = new AgentProperties();
        properties.setOrderDraftTtlSeconds(1800);
        properties.setOrderDraftMaxItems(50);
        properties.setOrderDraftMaxQuantity(99);
        properties.setOrderDraftConfirmationLockSeconds(120);
        return properties;
    }

    private ObjectMapper mapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return mapper;
    }
}
