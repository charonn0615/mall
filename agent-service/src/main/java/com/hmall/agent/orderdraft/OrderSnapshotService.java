package com.hmall.agent.orderdraft;

import com.hmall.api.client.CartClient;
import com.hmall.api.client.ItemClient;
import com.hmall.api.client.UserClient;
import com.hmall.api.dto.AddressDTO;
import com.hmall.api.dto.CartItemDTO;
import com.hmall.api.dto.ItemDTO;
import feign.FeignException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 创建订单草稿前的只读快照服务。
 *
 * <p>它只调用 GET 查询契约：购物车取得当前用户选择和数量，商品服务取得
 * 当前价格、状态和库存，用户服务取得并校验地址归属。任何客户端或模型
 * 提供的金额、数量、库存和地址文本都不会作为可信来源。</p>
 *
 * <p>确认接口后续还必须再次调用本服务或等价的 order-service 校验逻辑。
 * 这里生成的快照用于展示和检测变化，不是绕过确认前重查的缓存。</p>
 */
@Component
public class OrderSnapshotService {

    private static final int NORMAL_ITEM_STATUS = 1;

    private final CartClient cartClient;
    private final ItemClient itemClient;
    private final UserClient userClient;

    public OrderSnapshotService(CartClient cartClient,
                                ItemClient itemClient,
                                UserClient userClient) {
        this.cartClient = cartClient;
        this.itemClient = itemClient;
        this.userClient = userClient;
    }

    /**
     * 根据当前用户购物车构造价格草稿。
     *
     * @param userId 当前认证上下文中的用户 ID，仅用于参数和结果一致性校验
     * @param selectedItemIds 为空表示使用全部购物车商品，非空表示只选指定商品
     * @param addressId 当前用户选择的收货地址 ID
     * @return 由下游只读数据计算出的草稿快照
     */
    public DraftPricingSnapshot buildCartSnapshot(Long userId,
                                                   Collection<Long> selectedItemIds,
                                                   Long addressId) {
        validateUserId(userId);
        if (addressId == null || addressId <= 0) {
            throw new OrderDraftException("DRAFT_INVALID", "收货地址无效");
        }

        try {
            List<CartItemDTO> cartItems = cartClient.queryMyCart();
            List<CartItemDTO> selectedCartItems = selectCartItems(cartItems, selectedItemIds);
            if (selectedCartItems.isEmpty()) {
                throw new OrderDraftException("DRAFT_INVALID", "购物车中没有可下单商品");
            }

            Set<Long> itemIds = new HashSet<>();
            for (CartItemDTO cartItem : selectedCartItems) {
                itemIds.add(cartItem.getItemId());
            }
            List<ItemDTO> currentItems = itemClient.queryItemByIds(itemIds);
            Map<Long, ItemDTO> itemById = indexItems(currentItems);

            List<DraftPricingSnapshot.ItemSnapshot> snapshots = new ArrayList<>();
            long totalFee = 0L;
            for (CartItemDTO cartItem : selectedCartItems) {
                ItemDTO item = itemById.get(cartItem.getItemId());
                validateCurrentItem(item, cartItem);

                // 当前商品服务的 price 是核价来源；购物车里的 price/newPrice 只用于展示。
                int quantity = cartItem.getNum();
                int unitPrice = item.getPrice();
                snapshots.add(new DraftPricingSnapshot.ItemSnapshot(
                        item.getId(), item.getName(), quantity, unitPrice, item.getStock()));
                totalFee += (long) unitPrice * quantity;
                if (totalFee > Integer.MAX_VALUE) {
                    throw new OrderDraftException("DRAFT_INVALID", "订单金额超过上限");
                }
            }

            AddressDTO address;
            try {
                address = userClient.findAddressById(addressId);
            } catch (FeignException ex) {
                if (ex.status() == 400 || ex.status() == 403 || ex.status() == 404) {
                    throw new OrderDraftException("ADDRESS_NOT_OWNED", "收货地址不可用", ex);
                }
                throw ex;
            }
            if (address == null || address.getId() == null
                    || !addressId.equals(address.getId())) {
                throw new OrderDraftException("ADDRESS_NOT_OWNED", "收货地址不可用");
            }

            DraftPricingSnapshot.AddressSnapshot addressSnapshot =
                    new DraftPricingSnapshot.AddressSnapshot(
                            address.getId(), address.getProvince(), address.getCity(),
                            address.getTown(), address.getMobile(), address.getStreet(),
                            address.getContact());
            return new DraftPricingSnapshot(snapshots, addressSnapshot, (int) totalFee);
        } catch (OrderDraftException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            // 不把 Feign URL、堆栈和下游内部字段返回给用户或模型。
            throw new OrderDraftException("DOWNSTREAM_ERROR", "订单快照查询失败", ex);
        }
    }

    /**
     * 只从当前用户购物车中选择商品。
     *
     * <p>selectedItemIds 不是数量来源，也不能凭空增加购物车中不存在的商品。
     * 方法还拒绝重复商品 ID，避免同一商品被拆成两行后绕过数量限制。</p>
     */
    private List<CartItemDTO> selectCartItems(List<CartItemDTO> cartItems,
                                              Collection<Long> selectedItemIds) {
        if (cartItems == null || cartItems.isEmpty()) {
            return new ArrayList<>();
        }
        // 保留下游购物车返回顺序，让同一份快照的摘要和展示顺序稳定可复现。
        Map<Long, CartItemDTO> cartByItemId = new LinkedHashMap<>();
        for (CartItemDTO cartItem : cartItems) {
            if (cartItem == null || cartItem.getItemId() == null
                    || cartItem.getItemId() <= 0 || cartItem.getNum() == null
                    || cartItem.getNum() <= 0 || cartByItemId.put(cartItem.getItemId(), cartItem) != null) {
                throw new OrderDraftException("DRAFT_INVALID", "购物车数据无效");
            }
        }

        if (selectedItemIds == null || selectedItemIds.isEmpty()) {
            return new ArrayList<>(cartByItemId.values());
        }

        Set<Long> uniqueSelectedIds = new HashSet<>();
        List<CartItemDTO> selected = new ArrayList<>();
        for (Long itemId : selectedItemIds) {
            if (itemId == null || itemId <= 0 || !uniqueSelectedIds.add(itemId)) {
                throw new OrderDraftException("DRAFT_INVALID", "选择的商品 ID 无效");
            }
            CartItemDTO cartItem = cartByItemId.get(itemId);
            if (cartItem == null) {
                throw new OrderDraftException("DRAFT_INVALID", "选择的商品不在当前购物车");
            }
            selected.add(cartItem);
        }
        return selected;
    }

    /** 把下游结果按商品 ID 建索引，并拒绝重复结果造成的金额歧义。 */
    private Map<Long, ItemDTO> indexItems(List<ItemDTO> items) {
        Map<Long, ItemDTO> result = new HashMap<>();
        if (items == null) {
            return result;
        }
        for (ItemDTO item : items) {
            if (item == null || item.getId() == null || result.put(item.getId(), item) != null) {
                throw new OrderDraftException("DOWNSTREAM_ERROR", "商品服务返回数据无效");
            }
        }
        return result;
    }

    /** 确认商品存在、上架、价格和库存字段完整；库存变化仍需确认时重查。 */
    private void validateCurrentItem(ItemDTO item, CartItemDTO cartItem) {
        if (item == null) {
            throw new OrderDraftException("DRAFT_INVALID", "购物车商品不存在");
        }
        if (!Integer.valueOf(NORMAL_ITEM_STATUS).equals(item.getStatus())) {
            throw new OrderDraftException("PRICE_CHANGED", "商品已下架");
        }
        if (item.getPrice() == null || item.getPrice() < 0
                || item.getStock() == null || item.getStock() < cartItem.getNum()) {
            throw new OrderDraftException("STOCK_CHANGED", "商品库存不足");
        }
    }

    private void validateUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw new OrderDraftException("DRAFT_INVALID", "用户身份无效");
        }
    }
}
