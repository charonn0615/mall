package com.hmall.agent.orderdraft;

import com.hmall.api.client.CartClient;
import com.hmall.api.client.ItemClient;
import com.hmall.api.client.UserClient;
import com.hmall.api.dto.AddressDTO;
import com.hmall.api.dto.CartItemDTO;
import com.hmall.api.dto.ItemDTO;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 确认前只读快照服务测试。
 *
 * <p>验证快照金额完全来自商品服务当前价格，购物车只提供数量；地址必须
 * 由用户服务返回且 ID 与请求一致，任何客户端输入都不能成为可信来源。
 * 价格变化、下架和库存不足场景在这里产生稳定错误码，供确认流程阻断。</p>
 */
class OrderSnapshotServiceTest {

    private static final long USER_ID = 1L;

    private CartClient cartClient;
    private ItemClient itemClient;
    private UserClient userClient;
    private OrderSnapshotService service;

    @BeforeEach
    void setUp() {
        cartClient = mock(CartClient.class);
        itemClient = mock(ItemClient.class);
        userClient = mock(UserClient.class);
        service = new OrderSnapshotService(cartClient, itemClient, userClient);
    }

    @Test
    void buildCartSnapshotComputesTotalFromCurrentItemPrices() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 100, 1)));
        when(userClient.findAddressById(5L)).thenReturn(address(5L));

        DraftPricingSnapshot snapshot = service.buildCartSnapshot(USER_ID, null, 5L);

        assertThat(snapshot.getTotalFee()).isEqualTo(19800);
        assertThat(snapshot.getItems()).hasSize(1);
        assertThat(snapshot.getItems().get(0).getItemId()).isEqualTo(7L);
        assertThat(snapshot.getItems().get(0).getUnitPrice()).isEqualTo(9900);
        assertThat(snapshot.getItems().get(0).getStockAtSnapshot()).isEqualTo(100);
        assertThat(snapshot.getAddress().getAddressId()).isEqualTo(5L);
        verify(userClient).findAddressById(5L);
    }

    @Test
    void selectedItemIdsFilterTheCartAndKeepServerOrder() {
        when(cartClient.queryMyCart()).thenReturn(Arrays.asList(
                cartItem(7L, 2), cartItem(3L, 1), cartItem(9L, 5)));
        when(itemClient.queryItemByIds(anyCollection())).thenReturn(Arrays.asList(
                item(7L, "耳机", 9900, 100, 1),
                item(3L, "鼠标", 5000, 100, 1),
                item(9L, "键盘", 8000, 100, 1)));
        when(userClient.findAddressById(5L)).thenReturn(address(5L));

        DraftPricingSnapshot snapshot =
                service.buildCartSnapshot(USER_ID, List.of(3L, 7L), 5L);

        assertThat(snapshot.getItems()).extracting(DraftPricingSnapshot.ItemSnapshot::getItemId)
                .containsExactly(3L, 7L);
    }

    @Test
    void selectedItemNotInCartIsRejected() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, List.of(99L), 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void duplicateSelectedItemIdIsRejected() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, List.of(7L, 7L), 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void emptyCartProducesDraftInvalid() {
        when(cartClient.queryMyCart()).thenReturn(List.of());

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void invalidCartDataIsRejected() {
        CartItemDTO broken = new CartItemDTO();
        broken.setItemId(7L);
        broken.setNum(0);
        when(cartClient.queryMyCart()).thenReturn(List.of(broken));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void invalidAddressParameterIsRejectedBeforeDownstreamCalls() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, null))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
        verify(cartClient, never()).queryMyCart();
    }

    @Test
    void missingItemFromItemServiceIsRejected() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));
        when(itemClient.queryItemByIds(anyCollection())).thenReturn(List.of());

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void offShelfItemIsRejectedAsPriceChanged() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 100, 2)));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("PRICE_CHANGED");
    }

    @Test
    void insufficientStockIsRejectedAsStockChanged() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 50)));
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 30, 1)));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("STOCK_CHANGED");
    }

    @Test
    void addressReturnedByUserServiceMustMatchRequestedId() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 100, 1)));

        // 返回空地址。
        when(userClient.findAddressById(5L)).thenReturn(null);
        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("ADDRESS_NOT_OWNED");

        // 返回其他地址 ID，归属校验必须拒绝。
        when(userClient.findAddressById(5L)).thenReturn(address(99L));
        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("ADDRESS_NOT_OWNED");
    }

    @Test
    void userServiceRejectingAddressOwnershipMapsToAddressNotOwned() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 1)));
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 9900, 100, 1)));
        FeignException rejectedAddress = mock(FeignException.class);
        when(rejectedAddress.status()).thenReturn(400);
        when(userClient.findAddressById(5L)).thenThrow(rejectedAddress);

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("ADDRESS_NOT_OWNED");
    }

    @Test
    void totalFeeOverflowIsRejected() {
        when(cartClient.queryMyCart()).thenReturn(List.of(cartItem(7L, 2)));
        when(itemClient.queryItemByIds(anyCollection()))
                .thenReturn(List.of(item(7L, "耳机", 2000000000, 100, 1)));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
    }

    @Test
    void downstreamFailureIsWrappedAsDownstreamError() {
        when(cartClient.queryMyCart()).thenThrow(new RuntimeException("feign timeout"));

        assertThatThrownBy(() -> service.buildCartSnapshot(USER_ID, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DOWNSTREAM_ERROR");
    }

    @Test
    void invalidUserIdIsRejected() {
        assertThatThrownBy(() -> service.buildCartSnapshot(0L, null, 5L))
                .isInstanceOf(OrderDraftException.class)
                .extracting("errorCode").isEqualTo("DRAFT_INVALID");
        verify(cartClient, never()).queryMyCart();
    }

    private CartItemDTO cartItem(Long itemId, Integer num) {
        CartItemDTO dto = new CartItemDTO();
        dto.setItemId(itemId);
        dto.setNum(num);
        return dto;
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
        dto.setMobile("13800000000");
        dto.setStreet("某街 1 号");
        dto.setContact("张三");
        return dto;
    }
}
