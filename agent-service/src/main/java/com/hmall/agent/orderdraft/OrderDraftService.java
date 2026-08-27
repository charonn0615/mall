package com.hmall.agent.orderdraft;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmall.agent.config.AgentProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 订单草稿的 Redis 领域服务。
 *
 * <p>这个服务只负责草稿的生命周期和并发状态保护，不负责查询商品、
 * 计算最终订单或调用支付。后续 T3/T4 会在它之上接入只读快照服务和
 * order-service 专用提交接口。这样即便下游订单接口尚未开放，草稿层也
 * 可以独立验证用户隔离、TTL 和状态机。</p>
 *
 * <p>Redis 中使用 Hash 保存动态元数据和 JSON payload：status/version
 * 可以被 Lua 脚本原子比较和更新，复杂快照仍由 Jackson 统一序列化。
 * 确认锁使用 SET NX + 短租约，最终 SUBMITTED 更新再通过 Lua 同时校验
 * 锁令牌、状态和版本，避免两个并发确认都把同一草稿推进成功。</p>
 */
@Component
public class OrderDraftService {

    private static final String PAYLOAD_FIELD = "payload";
    private static final String STATUS_FIELD = "status";
    private static final String VERSION_FIELD = "version";
    private static final String EXPIRES_AT_FIELD = "expiresAt";
    private static final String EXPIRY_MARKER_VALUE = "1";
    private static final long EXPIRY_MARKER_RETENTION_SECONDS = 60L;

    /** 确认成功时校验锁、状态和版本并完成原子状态更新。 */
    private static final RedisScript<String> SUBMIT_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[2]) ~= ARGV[1] then return '-1' end "
                    + "if redis.call('hget', KEYS[1], 'status') ~= 'WAITING_CONFIRM' "
                    + "then return '-2' end "
                    + "if redis.call('hget', KEYS[1], 'version') ~= ARGV[2] "
                    + "then return '-3' end "
                    + "redis.call('hset', KEYS[1], 'status', 'SUBMITTED', "
                    + "'version', ARGV[3], 'payload', ARGV[4]) "
                    + "redis.call('del', KEYS[2]) return '1'",
            String.class);

    /** 只有持有锁令牌的请求才能释放确认锁，避免误删其他请求的锁。 */
    private static final RedisScript<String> RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "redis.call('del', KEYS[1]) return '1' end return '0'",
            String.class);

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    private final AgentProperties properties;

    public OrderDraftService(
            @Qualifier("agentRedisTemplate") RedisTemplate<String, String> redisTemplate,
            ObjectMapper objectMapper,
            AgentProperties properties) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        validateConfiguration();
    }

    /**
     * 创建并保存一个等待用户确认的草稿。
     *
     * <p>调用方必须先通过下游查询构造 pricingSnapshot；本方法只接受已经
     * 取得的服务端快照，并在写 Redis 前重新校验数量、金额、地址和哈希。
     * 方法不会接受 userId、金额或数量的自然语言文本，也不会调用任何写接口。</p>
     */
    public OrderDraft create(Long userId, String conversationId, String source,
                             DraftPricingSnapshot pricingSnapshot,
                             Integer paymentType) {
        validateUserId(userId);
        validateConversationId(conversationId);
        validateSource(source);
        validatePaymentType(paymentType);
        validatePricingSnapshot(pricingSnapshot);

        Instant now = Instant.now();
        OrderDraft draft = new OrderDraft();
        draft.setDraftId(newDraftId());
        draft.setUserId(userId);
        draft.setConversationId(conversationId);
        draft.setSource(source);
        // 快照已经完成服务端校验，直接进入等待确认态；DRAFT 是状态机文档中的瞬态。
        draft.setStatus(OrderDraftStatus.WAITING_CONFIRM);
        draft.setPricingSnapshot(pricingSnapshot);
        draft.setPaymentType(paymentType);
        draft.setCreatedAt(now);
        draft.setExpiresAt(now.plusSeconds(properties.getOrderDraftTtlSeconds()));
        draft.setVersion(1L);
        draft.setSnapshotHash(snapshotHash(pricingSnapshot));

        String key = OrderDraftKey.of(userId, draft.getDraftId());
        try {
            writeDraft(key, draft);
            writeExpiryMarker(key);
            return draft;
        } catch (OrderDraftException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
    }

    /**
     * 读取当前用户的草稿，并再次核对 payload 中的身份字段。
     *
     * <p>Redis key 已按 userId 分区，但 JSON 仍可能因人工运维、旧版本
     * 数据或程序缺陷而不可信。因此返回前同时检查 key 参数、payload userId、
     * draftId 和状态字段，任何不一致都按受控数据损坏处理。</p>
     */
    public OrderDraft get(Long userId, String draftId) {
        String key = OrderDraftKey.of(userId, draftId);
        Map<Object, Object> fields;
        try {
            fields = redisTemplate.opsForHash().entries(key);
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
        if (fields == null || fields.isEmpty()) {
            try {
                if (Boolean.TRUE.equals(redisTemplate.hasKey(expiryMarkerKey(key)))) {
                    throw new OrderDraftException("DRAFT_EXPIRED", "订单草稿已过期");
                }
            } catch (OrderDraftException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw unavailable(ex);
            }
            throw new OrderDraftException("DRAFT_NOT_FOUND", "订单草稿不存在");
        }

        OrderDraft draft = readDraft(fields);
        validateLoadedDraft(userId, draftId, draft, fields);
        if (draft.isExpired(Instant.now())) {
            throw new OrderDraftException("DRAFT_EXPIRED", "订单草稿已过期");
        }
        return draft;
    }

    /**
     * 比较确认前重新读取的快照与草稿快照。
     *
     * <p>确认流程不能只比较 totalFee：商品单价、数量、商品顺序、库存快照
     * 或收货地址任一字段变化都可能使用户看到的订单内容发生改变。使用与
     * 创建时相同的 SHA-256 规则比较完整快照，变化时保持草稿状态不变，
     * 让用户重新查看并确认新的内容。</p>
     */
    public void ensureSnapshotUnchanged(OrderDraft draft,
                                        DraftPricingSnapshot currentSnapshot) {
        if (draft == null || currentSnapshot == null) {
            throw new OrderDraftException("DRAFT_INVALID", "订单快照无效");
        }
        validatePricingSnapshot(currentSnapshot);
        if (!snapshotHash(currentSnapshot).equals(draft.getSnapshotHash())) {
            throw new OrderDraftException("PRICE_CHANGED", "确认前订单快照已变化");
        }
    }

    /**
     * 获取确认阶段的互斥租约。
     *
     * <p>锁只用于保护 Agent 在重新核价和提交期间的状态转换，不能替代
     * order-service 的数据库唯一索引。租约获取后调用方必须在 finally 中
     * 调用 releaseConfirmationLease；如果进程崩溃，Redis TTL 会自动释放锁。</p>
     */
    public ConfirmationLease acquireConfirmationLease(Long userId, String draftId) {
        OrderDraft draft = get(userId, draftId);
        if (draft.getStatus() != OrderDraftStatus.WAITING_CONFIRM) {
            throw new OrderDraftException("DRAFT_INVALID_STATE", "草稿当前不能确认");
        }

        String lockKey = OrderDraftKey.lockOf(userId, draftId);
        String token = UUID.randomUUID().toString();
        Boolean acquired;
        try {
            acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, token,
                    properties.getOrderDraftConfirmationLockSeconds(), TimeUnit.SECONDS);
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
        if (!Boolean.TRUE.equals(acquired)) {
            throw new OrderDraftException("DRAFT_CONCURRENT", "草稿正在被其他确认请求处理");
        }

        try {
            // SET NX 成功后再次读取，防止首次读取和加锁之间状态已经发生变化。
            OrderDraft lockedDraft = get(userId, draftId);
            if (lockedDraft.getStatus() != OrderDraftStatus.WAITING_CONFIRM
                    || lockedDraft.getVersion() != draft.getVersion()) {
                releaseConfirmationLease(userId, draftId, token);
                throw new OrderDraftException("DRAFT_CONCURRENT", "草稿状态已发生变化");
            }
            return new ConfirmationLease(userId, draftId, token, lockedDraft.getVersion());
        } catch (RuntimeException ex) {
            // get 失败时也要尽力释放本次已经取得的锁，避免等待 TTL 才恢复。
            releaseConfirmationLease(userId, draftId, token);
            throw ex;
        }
    }

    /**
     * 在订单服务成功返回后，把草稿原子推进到 SUBMITTED。
     *
     * <p>调用方必须传入 acquireConfirmationLease 返回的令牌和版本。
     * Lua 脚本会同时验证令牌、WAITING_CONFIRM 状态和旧版本，任何一个不匹配
     * 都不会写入 payload，避免重试请求覆盖新的状态。</p>
     */
    public OrderDraft markSubmitted(ConfirmationLease lease) {
        return markSubmitted(lease, null);
    }

    /**
     * 原子提交草稿，并绑定本次确认的幂等键摘要；摘要用于后续同键重放，
     * 不保存幂等键明文，也不改变订单服务的数据库幂等责任。
     */
    public OrderDraft markSubmitted(ConfirmationLease lease, String idempotencyKeyHash) {
        if (lease == null) {
            throw new OrderDraftException("DRAFT_INVALID", "确认租约无效");
        }
        String draftKey = OrderDraftKey.of(lease.getUserId(), lease.getDraftId());
        String lockKey = OrderDraftKey.lockOf(lease.getUserId(), lease.getDraftId());
        OrderDraft current = get(lease.getUserId(), lease.getDraftId());
        if (current.getVersion() != lease.getVersion()) {
            throw new OrderDraftException("DRAFT_CONCURRENT", "草稿版本已发生变化");
        }

        current.setStatus(OrderDraftStatus.SUBMITTED);
        current.setIdempotencyKeyHash(idempotencyKeyHash);
        current.setVersion(current.getVersion() + 1L);
        String payload = serialize(current);
        String result;
        try {
            result = redisTemplate.execute(SUBMIT_SCRIPT,
                    new org.springframework.data.redis.serializer.StringRedisSerializer(),
                    new org.springframework.data.redis.serializer.StringRedisSerializer(),
                    Arrays.asList(draftKey, lockKey), lease.getToken(),
                    String.valueOf(lease.getVersion()), String.valueOf(current.getVersion()),
                    payload);
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }

        if ("1".equals(result)) {
            return current;
        }
        if ("-1".equals(result)) {
            throw new OrderDraftException("DRAFT_CONCURRENT", "确认租约已失效");
        }
        if ("-2".equals(result)) {
            throw new OrderDraftException("DRAFT_INVALID_STATE", "草稿当前不能提交");
        }
        throw new OrderDraftException("DRAFT_CONCURRENT", "草稿版本已发生变化");
    }

    /**
     * 取消尚未提交的草稿。
     *
     * <p>取消同样经过短租约保护，避免确认请求在取消请求之后又把草稿提交。
     * 该方法只改变 Agent 草稿状态，不调用 order-service 的订单取消接口，
     * 因为已经提交的订单不属于草稿取消范围。</p>
     */
    public OrderDraft cancel(Long userId, String draftId) {
        ConfirmationLease lease = acquireDraftMutationLease(userId, draftId);
        try {
            OrderDraft draft = get(userId, draftId);
            if (draft.getStatus() != OrderDraftStatus.DRAFT
                    && draft.getStatus() != OrderDraftStatus.WAITING_CONFIRM) {
                throw new OrderDraftException("DRAFT_INVALID_STATE", "草稿当前不能取消");
            }
            draft.setStatus(OrderDraftStatus.CANCELLED);
            draft.setVersion(draft.getVersion() + 1L);
            writeDraft(OrderDraftKey.of(userId, draftId), draft);
            return draft;
        } finally {
            releaseConfirmationLease(userId, draftId, lease.getToken());
        }
    }

    /** 释放确认或取消租约，只允许持有相同 token 的请求删除锁。 */
    public void releaseConfirmationLease(Long userId, String draftId, String token) {
        if (token == null || token.trim().isEmpty()) {
            return;
        }
        String lockKey = OrderDraftKey.lockOf(userId, draftId);
        try {
            redisTemplate.execute(RELEASE_LOCK_SCRIPT,
                    new org.springframework.data.redis.serializer.StringRedisSerializer(),
                    new org.springframework.data.redis.serializer.StringRedisSerializer(),
                    Arrays.asList(lockKey), token);
        } catch (RuntimeException ex) {
            // 释放失败不能覆盖原始业务异常；Redis TTL 会最终清理锁。
        }
    }

    /** 取消场景只需要互斥，不需要暴露“确认租约”语义给 Controller。 */
    private ConfirmationLease acquireDraftMutationLease(Long userId, String draftId) {
        OrderDraft draft = get(userId, draftId);
        if (draft.getStatus() != OrderDraftStatus.DRAFT
                && draft.getStatus() != OrderDraftStatus.WAITING_CONFIRM) {
            throw new OrderDraftException("DRAFT_INVALID_STATE", "草稿当前不能修改");
        }
        String lockKey = OrderDraftKey.lockOf(userId, draftId);
        String token = UUID.randomUUID().toString();
        Boolean acquired;
        try {
            acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, token,
                    properties.getOrderDraftConfirmationLockSeconds(), TimeUnit.SECONDS);
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
        if (!Boolean.TRUE.equals(acquired)) {
            throw new OrderDraftException("DRAFT_CONCURRENT", "草稿正在被其他请求处理");
        }
        return new ConfirmationLease(userId, draftId, token, draft.getVersion());
    }

    /** 把草稿拆成 Hash 字段，方便 Lua 原子校验状态和版本。 */
    private void writeDraft(String key, OrderDraft draft) {
        Map<String, String> fields = new HashMap<>();
        fields.put(PAYLOAD_FIELD, serialize(draft));
        fields.put(STATUS_FIELD, draft.getStatus().name());
        fields.put(VERSION_FIELD, String.valueOf(draft.getVersion()));
        fields.put(EXPIRES_AT_FIELD, String.valueOf(draft.getExpiresAt().toEpochMilli()));
        redisTemplate.opsForHash().putAll(key, fields);
        redisTemplate.expire(key, properties.getOrderDraftTtlSeconds(), TimeUnit.SECONDS);
    }

    /** 主体 Hash 过期后短暂保留标记，以便向调用方返回稳定的过期语义。 */
    private void writeExpiryMarker(String draftKey) {
        String markerKey = expiryMarkerKey(draftKey);
        long retention = (long) properties.getOrderDraftTtlSeconds()
                + EXPIRY_MARKER_RETENTION_SECONDS;
        redisTemplate.opsForValue().set(markerKey, EXPIRY_MARKER_VALUE,
                retention, TimeUnit.SECONDS);
    }

    private String expiryMarkerKey(String draftKey) {
        return draftKey + ":expiry-marker";
    }

    /** 从 Hash 的 payload 恢复领域对象，字段完整性由 validateLoadedDraft 负责。 */
    private OrderDraft readDraft(Map<Object, Object> fields) {
        Object payload = fields.get(PAYLOAD_FIELD);
        if (!(payload instanceof String)) {
            throw new OrderDraftException("DRAFT_CORRUPTED", "订单草稿数据格式无效");
        }
        try {
            return objectMapper.readValue((String) payload, OrderDraft.class);
        } catch (Exception ex) {
            throw new OrderDraftException("DRAFT_CORRUPTED", "订单草稿无法读取", ex);
        }
    }

    /** 校验 Redis 元数据和 JSON payload，防止脏数据绕过用户隔离和版本控制。 */
    private void validateLoadedDraft(Long userId, String draftId, OrderDraft draft,
                                     Map<Object, Object> fields) {
        if (draft == null || !userId.equals(draft.getUserId())
                || !draftId.equals(draft.getDraftId()) || draft.getStatus() == null
                || draft.getPricingSnapshot() == null || draft.getExpiresAt() == null) {
            throw new OrderDraftException("DRAFT_CORRUPTED", "订单草稿数据格式无效");
        }
        if (!draft.getStatus().name().equals(String.valueOf(fields.get(STATUS_FIELD)))
                || !String.valueOf(draft.getVersion()).equals(String.valueOf(fields.get(VERSION_FIELD)))) {
            throw new OrderDraftException("DRAFT_CORRUPTED", "订单草稿版本数据不一致");
        }
    }

    /** 校验新增草稿的完整性，并重新核对 totalFee 与明细乘积。 */
    private void validatePricingSnapshot(DraftPricingSnapshot snapshot) {
        if (snapshot == null || snapshot.getAddress() == null
                || snapshot.getAddress().getAddressId() == null
                || snapshot.getAddress().getAddressId() <= 0
                || snapshot.getItems() == null || snapshot.getItems().isEmpty()
                || snapshot.getItems().size() > properties.getOrderDraftMaxItems()
                || snapshot.getTotalFee() == null || snapshot.getTotalFee() < 0) {
            throw new OrderDraftException("DRAFT_INVALID", "订单草稿快照无效");
        }

        Set<Long> itemIds = new HashSet<>();
        long calculatedTotal = 0L;
        for (DraftPricingSnapshot.ItemSnapshot item : snapshot.getItems()) {
            if (item == null || item.getItemId() == null || item.getItemId() <= 0
                    || item.getQuantity() == null || item.getQuantity() <= 0
                    || item.getQuantity() > properties.getOrderDraftMaxQuantity()
                    || item.getUnitPrice() == null || item.getUnitPrice() < 0
                    || !itemIds.add(item.getItemId())) {
                throw new OrderDraftException("DRAFT_INVALID", "订单商品明细无效");
            }
            if (item.getStockAtSnapshot() != null
                    && item.getStockAtSnapshot() < item.getQuantity()) {
                throw new OrderDraftException("STOCK_CHANGED", "商品库存不足");
            }
            calculatedTotal += (long) item.getUnitPrice() * item.getQuantity();
            if (calculatedTotal > Integer.MAX_VALUE) {
                throw new OrderDraftException("DRAFT_INVALID", "订单金额超过上限");
            }
        }
        if (calculatedTotal != snapshot.getTotalFee()) {
            throw new OrderDraftException("PRICE_CHANGED", "订单金额快照不一致");
        }
    }

    /** 生成只依赖服务端快照的摘要，后续幂等请求可用它检测内容篡改。 */
    private String snapshotHash(DraftPricingSnapshot snapshot) {
        try {
            byte[] bytes = objectMapper.writeValueAsString(snapshot)
                    .getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new OrderDraftException("DRAFT_SERIALIZATION_ERROR", "订单快照无法摘要", ex);
        }
    }

    private String serialize(OrderDraft draft) {
        try {
            return objectMapper.writeValueAsString(draft);
        } catch (JsonProcessingException ex) {
            throw new OrderDraftException("DRAFT_SERIALIZATION_ERROR", "订单草稿无法保存", ex);
        }
    }

    private void validateConfiguration() {
        if (properties.getOrderDraftTtlSeconds() < 60
                || properties.getOrderDraftTtlSeconds() > 7200
                || properties.getOrderDraftMaxItems() <= 0
                || properties.getOrderDraftMaxQuantity() <= 0
                || properties.getOrderDraftConfirmationLockSeconds() < 5
                || properties.getOrderDraftConfirmationLockSeconds() > 600) {
            throw new IllegalArgumentException("订单草稿配置超出安全边界");
        }
    }

    private void validateUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw new OrderDraftException("DRAFT_INVALID", "用户身份无效");
        }
    }

    private void validateConversationId(String conversationId) {
        if (conversationId == null || conversationId.trim().isEmpty()
                || conversationId.length() > 64
                || !conversationId.matches("[A-Za-z0-9._-]+")) {
            throw new OrderDraftException("DRAFT_INVALID", "会话标识无效");
        }
    }

    private void validateSource(String source) {
        if (!"CART".equals(source)) {
            throw new OrderDraftException("DRAFT_INVALID", "订单草稿来源无效");
        }
    }

    private void validatePaymentType(Integer paymentType) {
        if (paymentType == null || paymentType <= 0) {
            throw new OrderDraftException("DRAFT_INVALID", "支付类型无效");
        }
    }

    private String newDraftId() {
        return "d_" + UUID.randomUUID().toString().replace("-", "");
    }

    private OrderDraftException unavailable(RuntimeException cause) {
        return new OrderDraftException("DRAFT_UNAVAILABLE", "订单草稿存储暂时不可用", cause);
    }

    /**
     * 确认/取消期间的短期租约。
     *
     * <p>token 是随机值，不返回给前端，也不写入审计日志；它只在当前服务
     * 进程内传递给 Redis Lua 脚本，用来证明释放或提交动作确实持有锁。</p>
     */
    public static final class ConfirmationLease {
        private final Long userId;
        private final String draftId;
        private final String token;
        private final long version;

        private ConfirmationLease(Long userId, String draftId, String token, long version) {
            this.userId = userId;
            this.draftId = draftId;
            this.token = token;
            this.version = version;
        }

        public Long getUserId() { return userId; }
        public String getDraftId() { return draftId; }
        public String getToken() { return token; }
        public long getVersion() { return version; }
    }
}
