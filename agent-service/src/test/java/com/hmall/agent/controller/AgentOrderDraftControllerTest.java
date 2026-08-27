package com.hmall.agent.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hmall.agent.audit.AgentAuditRecord;
import com.hmall.agent.audit.AgentAuditService;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.orderdraft.DraftPricingSnapshot;
import com.hmall.agent.orderdraft.OrderDraft;
import com.hmall.agent.orderdraft.OrderDraftException;
import com.hmall.agent.orderdraft.OrderDraftKey;
import com.hmall.agent.orderdraft.OrderDraftService;
import com.hmall.agent.orderdraft.OrderSnapshotService;
import com.hmall.api.client.OrderClient;
import com.hmall.api.dto.OrderSubmissionCommand;
import com.hmall.api.dto.OrderSubmissionResult;
import com.hmall.common.advice.CommonExceptionAdvice;
import com.hmall.common.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 订单草稿 Controller 测试。
 *
 * <p>使用 standalone MockMvc：快照与订单客户端用 Mockito 模拟，草稿服务
 * 使用真实 OrderDraftService 但由 Mockito 模拟 Redis，从而覆盖“确认成功
 * 推进状态、价格变化/库存/地址越权阻断、租约释放、支付隔离”等完整链路，
 * 不需要任何基础设施。确认流程中的 ConfirmationLease 由真实服务产生，
 * 避免依赖私有构造函数。</p>
 */
class AgentOrderDraftControllerTest {

    private static final long USER_ID = 1L;
    private static final String IDEMPOTENCY_KEY = "client-key-12345678";

    private AgentProperties properties;
    private RedisTemplate<String, String> redisTemplate;
    private HashOperations<String, Object, Object> hashOperations;
    private ValueOperations<String, String> valueOperations;
    private OrderDraftService draftService;
    private OrderSnapshotService snapshotService;
    private OrderClient orderClient;
    private AgentAuditService auditService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = mapper();
        properties = new AgentProperties();
        properties.setOrderDraftTtlSeconds(1800);
        properties.setOrderDraftMaxItems(50);
        properties.setOrderDraftMaxQuantity(99);
        properties.setOrderDraftConfirmationLockSeconds(120);
        properties.setConfirmedOrderEnabled(true);

        redisTemplate = mock(RedisTemplate.class);
        hashOperations = mock(HashOperations.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        draftService = new OrderDraftService(redisTemplate, objectMapper, properties);
        snapshotService = mock(OrderSnapshotService.class);
        orderClient = mock(OrderClient.class);
        auditService = mock(AgentAuditService.class);
        UserContext.setUser(USER_ID);
    }

    @AfterEach
    void tearDown() {
        UserContext.removeUser();
    }

    // ------------------------------------------------------------------
    // 开关与鉴权
    // ------------------------------------------------------------------

    @Test
    void featureDisabledBlocksAllWriteEndpoints() throws Exception {
        properties.setConfirmedOrderEnabled(false);
        MockMvc mvc = mockMvc();

        mvc.perform(post("/agent/order-drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.msg").value(containsString("尚未开启")));

        mvc.perform(post("/agent/order-drafts/d_abc123/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isServiceUnavailable());

        verify(orderClient, never()).submitConfirmedOrder(anyString(), any());
        verify(orderClient, never()).markOrderPaySuccess(anyLong());
    }

    @Test
    void missingUserIsRejectedBeforeAnyDraftAccess() throws Exception {
        UserContext.removeUser();

        mockMvc().perform(post("/agent/order-drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.msg").value(containsString("请先登录")));
    }

    // ------------------------------------------------------------------
    // create / get
    // ------------------------------------------------------------------

    @Test
    void createReturnsWaitingConfirmDraftAndAuditsIt() throws Exception {
        DraftPricingSnapshot snapshot = snapshot();
        // 创建请求不携带 itemIds，Controller 会原样传 null，由快照服务选择全部购物车。
        when(snapshotService.buildCartSnapshot(eq(USER_ID), isNull(), eq(5L)))
                .thenReturn(snapshot);

        mockMvc().perform(post("/agent/order-drafts")
                        .header("X-Trace-Id", "trace-42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.draftId").isNotEmpty())
                .andExpect(jsonPath("$.status").value("WAITING_CONFIRM"))
                .andExpect(jsonPath("$.totalFee").value(19800))
                .andExpect(jsonPath("$.paymentStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.traceId").value("trace-42"));

        ArgumentCaptor<AgentAuditRecord> captor = ArgumentCaptor.forClass(AgentAuditRecord.class);
        verify(auditService).record(captor.capture());
        AgentAuditRecord audit = captor.getValue();
        assertThat(audit.getTraceId()).isEqualTo("trace-42");
        assertThat(audit.getUserId()).isEqualTo(USER_ID);
        assertThat(audit.getDraftId()).isNotBlank();
        assertThat(audit.getStatusTransition()).isEqualTo("CREATED->WAITING_CONFIRM");
        assertThat(audit.getRepricingResult()).isEqualTo("SUCCESS");
        assertThat(audit.isSuccess()).isTrue();
    }

    @Test
    void getReturnsOwnersDraftAndMasksSensitiveFields() throws Exception {
        OrderDraft draft = waitingDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));

        mockMvc().perform(get("/agent/order-drafts/" + draft.getDraftId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING_CONFIRM"))
                .andExpect(jsonPath("$.address.mobile").value("138****0000"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void getCannotReadAnotherUsersDraft() throws Exception {
        OrderDraft draft = waitingDraft();

        UserContext.setUser(2L);
        mockMvc().perform(get("/agent/order-drafts/" + draft.getDraftId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.msg").value(containsString("不存在")));
    }

    // ------------------------------------------------------------------
    // confirm 校验
    // ------------------------------------------------------------------

    @Test
    void confirmWithoutIdempotencyKeyIsRejected() throws Exception {
        mockMvc().perform(post("/agent/order-drafts/d_abc123/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.msg").value(containsString("Idempotency-Key")));
    }

    @Test
    void confirmWithInvalidIdempotencyKeyIsRejected() throws Exception {
        mockMvc().perform(post("/agent/order-drafts/d_abc123/confirm")
                        .header("Idempotency-Key", "short")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isConflict());
    }

    @Test
    void confirmRequiresExactConfirmationText() throws Exception {
        mockMvc().perform(post("/agent/order-drafts/d_abc123/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmation\":\"maybe\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value(containsString("CONFIRM")));
    }

    // ------------------------------------------------------------------
    // confirm 成功与阻断
    // ------------------------------------------------------------------

    @Test
    void confirmSuccessSubmitsOrderAndMarksDraftSubmitted() throws Exception {
        OrderDraft draft = stubConfirmFlow(snapshot(), submittedResult(100L));

        mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId() + "/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.orderId").value(100))
                .andExpect(jsonPath("$.paymentStatus").value("UNPAID"));

        verify(orderClient).submitConfirmedOrder(eq(IDEMPOTENCY_KEY),
                any(OrderSubmissionCommand.class));
        // 支付隔离：确认流程永远不能调用支付成功接口。
        verify(orderClient, never()).markOrderPaySuccess(anyLong());

        ArgumentCaptor<AgentAuditRecord> captor = ArgumentCaptor.forClass(AgentAuditRecord.class);
        verify(auditService).record(captor.capture());
        AgentAuditRecord audit = captor.getValue();
        assertThat(audit.getDraftId()).isEqualTo(draft.getDraftId());
        assertThat(audit.getStatusTransition()).isEqualTo("WAITING_CONFIRM->SUBMITTED");
        assertThat(audit.getRepricingResult()).isEqualTo("SUCCESS");
        assertThat(audit.getOrderId()).isEqualTo(100L);
        assertThat(audit.isSuccess()).isTrue();
    }

    @Test
    void priceChangeBlocksConfirmBeforeOrderServiceCall() throws Exception {
        DraftPricingSnapshot changed = new DraftPricingSnapshot(
                List.of(new DraftPricingSnapshot.ItemSnapshot(7L, "耳机", 2, 10000, 100)),
                snapshot().getAddress(), 20000);
        OrderDraft draft = stubConfirmFlow(changed, submittedResult(100L));

        mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId() + "/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.msg").value(containsString("快照已变化")));

        verify(orderClient, never()).submitConfirmedOrder(anyString(), any());
    }

    @Test
    void stockChangeBlocksConfirmBeforeOrderServiceCall() throws Exception {
        when(snapshotService.buildCartSnapshot(eq(USER_ID), anyCollection(), eq(5L)))
                .thenThrow(new OrderDraftException("STOCK_CHANGED", "商品库存不足"));
        OrderDraft draft = stubConfirmFlow(null, submittedResult(100L));

        mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId() + "/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isConflict());

        verify(orderClient, never()).submitConfirmedOrder(anyString(), any());
    }

    @Test
    void addressNotOwnedBlocksConfirmBeforeOrderServiceCall() throws Exception {
        when(snapshotService.buildCartSnapshot(eq(USER_ID), anyCollection(), eq(5L)))
                .thenThrow(new OrderDraftException("ADDRESS_NOT_OWNED", "收货地址不可用"));
        OrderDraft draft = stubConfirmFlow(null, submittedResult(100L));

        mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId() + "/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isForbidden());

        verify(orderClient, never()).submitConfirmedOrder(anyString(), any());
    }

    @Test
    void downstreamFailureIsSanitizedAndNotReturnedToClient() throws Exception {
        OrderDraft draft = stubConfirmFlow(snapshot(), null);
        when(orderClient.submitConfirmedOrder(anyString(), any()))
                .thenThrow(new RuntimeException(
                        "feign.FeignException: connection refused at http://order-service/confirmed"));

        MvcResult result = mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId()
                                + "/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.msg").value(containsString("订单服务暂时不可用")))
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("feign", "connection", "http://order-service");
    }

    @Test
    void invalidDownstreamResultIsRejected() throws Exception {
        OrderSubmissionResult invalid = new OrderSubmissionResult();
        invalid.setOrderId(100L);
        invalid.setStatus("PAYMENT_SUCCESS");
        invalid.setPaymentStatus("PAID");
        OrderDraft draft = stubConfirmFlow(snapshot(), invalid);

        mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId() + "/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.msg").value(containsString("结果无效")));
    }

    @Test
    void concurrentConfirmIsRejectedWithConflict() throws Exception {
        OrderDraftService blockedService = mock(OrderDraftService.class);
        when(blockedService.acquireConfirmationLease(anyLong(), anyString()))
                .thenThrow(new OrderDraftException("DRAFT_CONCURRENT", "草稿正在被其他确认请求处理"));

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AgentOrderDraftController(
                        properties, blockedService, snapshotService, orderClient, auditService))
                .setControllerAdvice(new CommonExceptionAdvice())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();

        mvc.perform(post("/agent/order-drafts/d_abc123/confirm")
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.msg").value(containsString("其他确认请求")));

        verify(orderClient, never()).submitConfirmedOrder(anyString(), any());
    }

    @Test
    void cancelMovesWaitingDraftToCancelled() throws Exception {
        OrderDraft draft = waitingDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);
        // 取消流程只释放租约：execute 的 varargs 只有 token 一个元素。
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any())).thenReturn("1");

        mockMvc().perform(post("/agent/order-drafts/" + draft.getDraftId() + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    // ------------------------------------------------------------------
    // 审计日志：只记录幂等键哈希
    // ------------------------------------------------------------------

    @Test
    void auditLogContainsDraftFieldsAndKeyHashButNeverRawKey() throws Exception {
        OrderDraft draft = stubConfirmFlow(snapshot(), submittedResult(100L));
        AgentAuditService realAudit = new AgentAuditService(objectMapper);

        Logger auditLogger = (Logger) LoggerFactory.getLogger("AGENT_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new AgentOrderDraftController(
                            properties, draftService, snapshotService, orderClient, realAudit))
                    .setControllerAdvice(new CommonExceptionAdvice())
                    .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                    .build();

            mvc.perform(post("/agent/order-drafts/" + draft.getDraftId() + "/confirm")
                            .header("Idempotency-Key", IDEMPOTENCY_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(confirmBody()))
                    .andExpect(status().isOk());

            String message = appender.list.get(appender.list.size() - 1).getFormattedMessage();
            String json = message.substring(message.indexOf('{'));
            assertThat(json).contains("\"draftId\":\"" + draft.getDraftId() + "\"");
            assertThat(json).contains("\"statusTransition\":\"WAITING_CONFIRM->SUBMITTED\"");
            assertThat(json).contains("\"repricingResult\":\"SUCCESS\"");
            assertThat(json).contains("\"orderId\":100");
            assertThat(json).contains("\"idempotencyKeyHash\":\""
                    + realAudit.sha256Hex(IDEMPOTENCY_KEY) + "\"");
            assertThat(json).doesNotContain(IDEMPOTENCY_KEY);
            assertThat(json).doesNotContain("client-key");
        } finally {
            auditLogger.detachAppender(appender);
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MockMvc mockMvc() {
        return MockMvcBuilders.standaloneSetup(new AgentOrderDraftController(
                        properties, draftService, snapshotService, orderClient, auditService))
                .setControllerAdvice(new CommonExceptionAdvice())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    /** 预置确认流程所需的 Redis 与订单客户端桩。 */
    private OrderDraft stubConfirmFlow(DraftPricingSnapshot recheckedSnapshot,
                                       OrderSubmissionResult submission) {
        OrderDraft draft = waitingDraft();
        when(hashOperations.entries(OrderDraftKey.of(USER_ID, draft.getDraftId())))
                .thenReturn(fieldsOf(draft));
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class)))
                .thenReturn(true);
        // Mockito 4.x 对 varargs 按展开后的元素逐个匹配：markSubmitted 的
        // execute 有 4 个 vararg（token、旧版本、新版本、payload）。
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class),
                any(RedisSerializer.class), anyList(), any(), any(), any(), any()))
                .thenReturn("1");
        if (recheckedSnapshot != null) {
            when(snapshotService.buildCartSnapshot(eq(USER_ID), anyCollection(), eq(5L)))
                    .thenReturn(recheckedSnapshot);
        }
        if (submission != null) {
            when(orderClient.submitConfirmedOrder(anyString(), any(OrderSubmissionCommand.class)))
                    .thenReturn(submission);
        }
        return draft;
    }

    private OrderSubmissionResult submittedResult(Long orderId) {
        OrderSubmissionResult result = new OrderSubmissionResult();
        result.setOrderId(orderId);
        result.setStatus("SUBMITTED");
        result.setPaymentStatus("UNPAID");
        return result;
    }

    private OrderDraft waitingDraft() {
        return draftService.create(USER_ID, "conv-1", "CART", snapshot(), 2);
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

    private String createBody() {
        return "{\"conversationId\":\"conv-1\",\"source\":\"CART\",\"addressId\":5,"
                + "\"paymentType\":2}";
    }

    private String confirmBody() {
        return "{\"confirmation\":\"CONFIRM\"}";
    }

    private ObjectMapper mapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return mapper;
    }
}
