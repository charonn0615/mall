package com.hmall.trade.service.impl;

import com.hmall.api.client.CartClient;
import com.hmall.api.client.ItemClient;
import com.hmall.api.client.UserClient;
import com.hmall.api.dto.AddressDTO;
import com.hmall.api.dto.ItemDTO;
import com.hmall.api.dto.OrderDetailDTO;
import com.hmall.api.dto.OrderFormDTO;
import com.hmall.api.dto.OrderSubmissionCommand;
import com.hmall.api.dto.OrderSubmissionResult;
import com.hmall.api.security.OrderSubmissionHash;
import com.hmall.common.exception.BadRequestException;
import com.hmall.common.utils.UserContext;
import com.hmall.trade.constants.MQConstants;
import com.hmall.trade.domain.po.Order;
import com.hmall.trade.domain.po.OrderDetail;
import com.hmall.trade.domain.po.OrderIdempotency;
import com.hmall.trade.mapper.OrderIdempotencyMapper;
import com.hmall.trade.mapper.OrderMapper;
import com.hmall.trade.service.IOrderDetailService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 确认式订单提交（幂等）单元测试。
 *
 * <p>覆盖首次提交、同键重放、同键冲突、PROCESSING 重放、并发抢占、
 * 地址越权、请求摘要篡改、价格/库存/下架校验和库存扣减失败回滚。
 * 使用 Mockito 模拟所有下游客户端与 Mapper，并通过
 * ReflectionTestUtils 注入 OrderMapper，保证 save() 走真实 ServiceImpl
 * 逻辑而不依赖任何数据库。</p>
 */
class OrderServiceImplTest {

    private static final long USER_ID = 1L;
    private static final String DRAFT_ID = "d_abc123";
    private static final String IDEMPOTENCY_KEY = "client-key-12345678";

    private ItemClient itemClient;
    private IOrderDetailService detailService;
    private CartClient cartClient;
    private RabbitTemplate rabbitTemplate;
    private UserClient userClient;
    private OrderIdempotencyMapper idempotencyMapper;
    private OrderMapper orderMapper;
    private OrderServiceImpl service;

    @BeforeEach
    void setUp() {
        itemClient = mock(ItemClient.class);
        detailService = mock(IOrderDetailService.class);
        cartClient = mock(CartClient.class);
        rabbitTemplate = mock(RabbitTemplate.class);
        userClient = mock(UserClient.class);
        idempotencyMapper = mock(OrderIdempotencyMapper.class);
        orderMapper = mock(OrderMapper.class);

        service = new OrderServiceImpl(itemClient, detailService, cartClient,
                rabbitTemplate, userClient, idempotencyMapper);
        // ServiceImpl.save() 依赖 baseMapper；单测注入 Mock 让保存产生订单 ID。
        ReflectionTestUtils.setField(service, "baseMapper", orderMapper);
        when(orderMapper.insert(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(100L);
            return 1;
        });

        UserContext.setUser(USER_ID);
    }

    @AfterEach
    void tearDown() {
        UserContext.removeUser();
    }

    // ------------------------------------------------------------------
    // 首次提交
    // ------------------------------------------------------------------

    @Test
    void firstSubmissionCreatesOrderAndMarksIdempotencySucceeded() {
        OrderSubmissionCommand command = command();
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY)).thenReturn(null);
        AtomicReference<String> insertedStatus = new AtomicReference<>();
        AtomicReference<Long> insertedOrderId = new AtomicReference<>();
        // 生产代码在 insertIfAbsent 后复用同一个 newRecord 对象改写为
        // SUCCEEDED，因此插入瞬间的状态必须用 doAnswer 快照断言，而不是
        // 等到断言时读取已被改写的结果。
        when(idempotencyMapper.insertIfAbsent(any(OrderIdempotency.class)))
                .thenAnswer(invocation -> {
                    OrderIdempotency record = invocation.getArgument(0);
                    insertedStatus.set(record.getResultStatus());
                    insertedOrderId.set(record.getOrderId());
                    return 1;
                });
        when(userClient.findAddressById(5L)).thenReturn(address(5L));
        when(itemClient.queryItemByIds(anyCollection())).thenReturn(List.of(item()));

        OrderSubmissionResult result = service.submitConfirmedOrder(command);

        assertThat(result.getStatus()).isEqualTo("SUBMITTED");
        assertThat(result.getPaymentStatus()).isEqualTo("UNPAID");
        assertThat(result.getOrderId()).isEqualTo(100L);

        ArgumentCaptor<OrderIdempotency> insertCaptor =
                ArgumentCaptor.forClass(OrderIdempotency.class);
        verify(idempotencyMapper).insertIfAbsent(insertCaptor.capture());
        OrderIdempotency inserted = insertCaptor.getValue();
        assertThat(inserted.getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getDraftId()).isEqualTo(DRAFT_ID);
        assertThat(inserted.getIdempotencyKey()).isEqualTo(IDEMPOTENCY_KEY);
        assertThat(inserted.getRequestHash()).isEqualTo(OrderSubmissionHash.of(command));
        // 插入瞬间快照：PROCESSING 且尚未绑定订单 ID。
        assertThat(insertedStatus.get()).isEqualTo("PROCESSING");
        assertThat(insertedOrderId.get()).isNull();

        ArgumentCaptor<OrderIdempotency> updateCaptor =
                ArgumentCaptor.forClass(OrderIdempotency.class);
        verify(idempotencyMapper).updateById(updateCaptor.capture());
        assertThat(updateCaptor.getValue().getResultStatus()).isEqualTo("SUCCEEDED");
        assertThat(updateCaptor.getValue().getOrderId()).isEqualTo(100L);

        verify(itemClient).deductStock(anyList());
        verify(cartClient).deleteCartItemByIds(anyCollection());
        verify(rabbitTemplate).convertAndSend(eq(MQConstants.DELAY_EXCHANGE_NAME),
                eq(MQConstants.DELAY_ORDER_KEY), eq(100L), any(MessagePostProcessor.class));
    }

    @Test
    void createOrderComputesTotalFromServerPricesAndPersistsOrder() {
        OrderFormDTO form = new OrderFormDTO();
        form.setAddressId(5L);
        form.setPaymentType(2);
        form.setDetails(List.of(new OrderDetailDTO().setItemId(7L).setNum(2)));
        when(itemClient.queryItemByIds(anyCollection())).thenReturn(List.of(item()));

        Long orderId = service.createOrder(form);

        assertThat(orderId).isEqualTo(100L);
        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order order = orderCaptor.getValue();
        assertThat(order.getTotalFee()).isEqualTo(19800);
        assertThat(order.getUserId()).isEqualTo(USER_ID);
        assertThat(order.getPaymentType()).isEqualTo(2);
        assertThat(order.getStatus()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<OrderDetail>> detailsCaptor =
                ArgumentCaptor.forClass(Collection.class);
        verify(detailService).saveBatch(detailsCaptor.capture());
        OrderDetail detail = detailsCaptor.getValue().iterator().next();
        assertThat(detail.getOrderId()).isEqualTo(100L);
        assertThat(detail.getItemId()).isEqualTo(7L);
        assertThat(detail.getPrice()).isEqualTo(9900);
    }

    // ------------------------------------------------------------------
    // 幂等重放与冲突
    // ------------------------------------------------------------------

    @Test
    void sameKeyReplayReturnsOriginalOrderWithoutAnySideEffects() {
        OrderSubmissionCommand command = command();
        OrderIdempotency existing = idempotencyRecord("SUCCEEDED", 55L,
                OrderSubmissionHash.of(command));
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY))
                .thenReturn(existing);

        OrderSubmissionResult result = service.submitConfirmedOrder(command);

        assertThat(result.getOrderId()).isEqualTo(55L);
        assertThat(result.getStatus()).isEqualTo("SUBMITTED");
        verify(idempotencyMapper, never()).insertIfAbsent(any());
        verify(userClient, never()).findAddressById(anyLong());
        verify(itemClient, never()).queryItemByIds(anyCollection());
        verify(orderMapper, never()).insert(any());
        verify(cartClient, never()).deleteCartItemByIds(anyCollection());
    }

    @Test
    void sameKeyWithDifferentContentIsRejectedAsConflict() {
        OrderSubmissionCommand command = command();
        OrderIdempotency existing = idempotencyRecord("SUCCEEDED", 55L, "0".repeat(64));
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY))
                .thenReturn(existing);

        assertThatThrownBy(() -> service.submitConfirmedOrder(command))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("IDEMPOTENCY_CONFLICT");
        verify(orderMapper, never()).insert(any());
    }

    @Test
    void processingReplayIsRejectedWithoutDuplicatingOrder() {
        OrderSubmissionCommand command = command();
        OrderIdempotency existing = idempotencyRecord("PROCESSING", null,
                OrderSubmissionHash.of(command));
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY))
                .thenReturn(existing);

        assertThatThrownBy(() -> service.submitConfirmedOrder(command))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("正在处理");
        verify(orderMapper, never()).insert(any());
    }

    @Test
    void concurrentInsertLoserReturnsWinnersExistingResult() {
        OrderSubmissionCommand command = command();
        OrderIdempotency existing = idempotencyRecord("SUCCEEDED", 55L,
                OrderSubmissionHash.of(command));
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY))
                .thenReturn(null, existing);
        when(idempotencyMapper.insertIfAbsent(any(OrderIdempotency.class))).thenReturn(0);

        OrderSubmissionResult result = service.submitConfirmedOrder(command);

        assertThat(result.getOrderId()).isEqualTo(55L);
        verify(userClient, never()).findAddressById(anyLong());
        verify(itemClient, never()).queryItemByIds(anyCollection());
    }

    @Test
    void concurrentInsertWithoutExistingRecordFailsSafely() {
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY))
                .thenReturn(null, null);
        when(idempotencyMapper.insertIfAbsent(any(OrderIdempotency.class))).thenReturn(0);

        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("幂等记录不可用");
        verify(orderMapper, never()).insert(any());
    }

    // ------------------------------------------------------------------
    // 命令校验与越权
    // ------------------------------------------------------------------

    @Test
    void requestHashTamperingIsRejectedBeforeDatabaseAccess() {
        OrderSubmissionCommand command = command();
        command.setRequestHash("f".repeat(64));

        assertThatThrownBy(() -> service.submitConfirmedOrder(command))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("请求摘要不一致");
        verify(idempotencyMapper, never()).selectByUserAndKey(anyLong(), anyString());
    }

    @Test
    void userMismatchIsRejected() {
        OrderSubmissionCommand command = command();
        command.setUserId(999L);

        assertThatThrownBy(() -> service.submitConfirmedOrder(command))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("用户不匹配");
    }

    @Test
    void invalidCommandFieldsAreRejectedBeforeAnyWrite() {
        assertInvalid(commandWith(command -> command.setIdempotencyKey("short")),
                "Idempotency-Key 无效");
        assertInvalid(commandWith(command -> command.setDraftId("bad id")),
                "订单草稿标识无效");
        assertInvalid(commandWith(command -> command.setRequestHash("xyz")),
                "订单确认请求摘要无效");
        assertInvalid(commandWith(command -> command.setAddressId(null)),
                "订单地址或支付类型无效");
        assertInvalid(commandWith(command -> command.setPaymentType(5)),
                "订单地址或支付类型无效");
        assertInvalid(commandWith(command -> command.setDetails(List.of())),
                "订单商品明细无效");
        assertInvalid(commandWith(command -> command.setDetails(null)),
                "订单商品明细无效");
        assertInvalid(commandWith(command -> command.setDetails(List.of(
                new OrderDetailDTO().setItemId(7L).setNum(100)))),
                "订单商品明细无效");
        assertInvalid(commandWith(command -> command.setDetails(List.of(
                new OrderDetailDTO().setItemId(7L).setNum(1),
                new OrderDetailDTO().setItemId(7L).setNum(1)))),
                "订单商品明细无效");

        verify(idempotencyMapper, never()).selectByUserAndKey(anyLong(), anyString());
        verify(idempotencyMapper, never()).insertIfAbsent(any());
    }

    @Test
    void addressNotOwnedIsRejectedBeforeOrderCreation() {
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY)).thenReturn(null);
        when(idempotencyMapper.insertIfAbsent(any(OrderIdempotency.class))).thenReturn(1);
        when(userClient.findAddressById(5L)).thenReturn(null);

        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("收货地址不属于当前用户");
        verify(orderMapper, never()).insert(any());
        verify(itemClient, never()).queryItemByIds(anyCollection());
        verify(detailService, never()).saveBatch(anyCollection());
        verify(cartClient, never()).deleteCartItemByIds(anyCollection());
    }

    // ------------------------------------------------------------------
    // 价格 / 库存 / 下架
    // ------------------------------------------------------------------

    @Test
    void insufficientStockIsRejected() {
        stubSuccessfulPreconditions();
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 1, 1)));

        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("库存不足");
        verify(orderMapper, never()).insert(any());
    }

    @Test
    void offShelfOrInvalidPriceItemIsRejected() {
        stubSuccessfulPreconditions();
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", null, 100, 1)));
        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("商品已下架或价格无效");

        stubSuccessfulPreconditions();
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 100, 2)));
        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("商品已下架或价格无效");
    }

    @Test
    void missingItemIsRejected() {
        stubSuccessfulPreconditions();
        when(itemClient.queryItemByIds(anyCollection())).thenReturn(List.of());

        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("商品不存在");
    }

    // ------------------------------------------------------------------
    // 回滚
    // ------------------------------------------------------------------

    @Test
    void stockDeductFailurePropagatesAndLeavesIdempotencyUnmarked() {
        stubSuccessfulPreconditions();
        when(itemClient.queryItemByIds(anyCollection())).thenReturn(List.of(item()));
        doThrow(new RuntimeException("deduct failed")).when(itemClient).deductStock(anyList());

        assertThatThrownBy(() -> service.submitConfirmedOrder(command()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("库存不足");
        // 事务回滚语义：幂等记录绝不能被标记 SUCCEEDED。
        verify(idempotencyMapper, never()).updateById(any());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void stubSuccessfulPreconditions() {
        when(idempotencyMapper.selectByUserAndKey(USER_ID, IDEMPOTENCY_KEY)).thenReturn(null);
        when(idempotencyMapper.insertIfAbsent(any(OrderIdempotency.class))).thenReturn(1);
        when(userClient.findAddressById(5L)).thenReturn(address(5L));
    }

    private void assertInvalid(OrderSubmissionCommand command, String message) {
        assertThatThrownBy(() -> service.submitConfirmedOrder(command))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining(message);
    }

    private OrderSubmissionCommand commandWith(
            java.util.function.Consumer<OrderSubmissionCommand> mutation) {
        OrderSubmissionCommand command = command();
        mutation.accept(command);
        return command;
    }

    private OrderSubmissionCommand command() {
        OrderSubmissionCommand command = new OrderSubmissionCommand();
        command.setUserId(USER_ID);
        command.setDraftId(DRAFT_ID);
        command.setIdempotencyKey(IDEMPOTENCY_KEY);
        command.setAddressId(5L);
        command.setPaymentType(2);
        command.setDetails(List.of(new OrderDetailDTO().setItemId(7L).setNum(2)));
        command.setRequestHash(OrderSubmissionHash.of(command));
        return command;
    }

    private OrderIdempotency idempotencyRecord(String resultStatus, Long orderId,
                                               String requestHash) {
        OrderIdempotency record = new OrderIdempotency();
        record.setId(1L);
        record.setUserId(USER_ID);
        record.setDraftId(DRAFT_ID);
        record.setIdempotencyKey(IDEMPOTENCY_KEY);
        record.setRequestHash(requestHash);
        record.setOrderId(orderId);
        record.setResultStatus(resultStatus);
        return record;
    }

    private ItemDTO item() {
        return item(7L, "耳机", 9900, 100, 1);
    }

    private ItemDTO item(Long id, String name, Integer price, Integer stock, Integer status) {
        ItemDTO dto = new ItemDTO();
        dto.setId(id);
        dto.setName(name);
        dto.setPrice(price);
        dto.setStock(stock);
        dto.setStatus(status);
        return dto;
    }

    private AddressDTO address(Long id) {
        AddressDTO dto = new AddressDTO();
        dto.setId(id);
        dto.setProvince("北京");
        dto.setCity("北京");
        dto.setTown("朝阳");
        dto.setStreet("某街 1 号");
        dto.setContact("张三");
        return dto;
    }
}
