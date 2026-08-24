package com.hmall.trade.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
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
import com.hmall.trade.mapper.OrderMapper;
import com.hmall.trade.mapper.OrderIdempotencyMapper;
import com.hmall.trade.service.IOrderDetailService;
import com.hmall.trade.service.IOrderService;
import io.seata.spring.annotation.GlobalTransactional;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <p>
 * 服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2023-05-05
 */
@Service
@RequiredArgsConstructor
public class OrderServiceImpl extends ServiceImpl<OrderMapper, Order> implements IOrderService {
    private static final String IDEMPOTENCY_PROCESSING = "PROCESSING";
    private static final String IDEMPOTENCY_SUCCEEDED = "SUCCEEDED";
    private static final int NORMAL_ITEM_STATUS = 1;
    private static final int MAX_CONFIRMED_ITEMS = 50;
    private static final int MAX_CONFIRMED_QUANTITY = 99;

    private final ItemClient itemClient;
    private final IOrderDetailService detailService;
    private final CartClient cartClient;
    private final RabbitTemplate rabbitTemplate;
    private final UserClient userClient;
    private final OrderIdempotencyMapper orderIdempotencyMapper;

    @Override
    @GlobalTransactional
    public Long createOrder(OrderFormDTO orderFormDTO) {
        // 1.订单数据
        Order order = new Order();
        // 1.1.查询商品
        List<OrderDetailDTO> detailDTOS = orderFormDTO.getDetails();
        validateOrderDetails(detailDTOS);
        // 1.2.获取商品id和数量的Map
        Map<Long, Integer> itemNumMap = detailDTOS.stream()
                .collect(Collectors.toMap(OrderDetailDTO::getItemId, OrderDetailDTO::getNum));
        Set<Long> itemIds = itemNumMap.keySet();
        // 1.3.查询商品
        List<ItemDTO> items = itemClient.queryItemByIds(itemIds);
        if (items == null || items.size() < itemIds.size()) {
            throw new BadRequestException("商品不存在");
        }
        // 1.4.基于商品价格、购买数量计算商品总价：totalFee
        long total = 0L;
        for (ItemDTO item : items) {
            Integer quantity = itemNumMap.get(item.getId());
            if (item.getPrice() == null || !Integer.valueOf(NORMAL_ITEM_STATUS).equals(item.getStatus())) {
                throw new BadRequestException("商品已下架或价格无效");
            }
            if (item.getStock() == null || item.getStock() < quantity) {
                throw new BadRequestException("库存不足");
            }
            total += (long) item.getPrice() * quantity;
            if (total > Integer.MAX_VALUE) {
                throw new BadRequestException("订单金额超过上限");
            }
        }
        order.setTotalFee((int) total);
        // 1.5.其它属性
        order.setPaymentType(orderFormDTO.getPaymentType());
        order.setUserId(UserContext.getUser());
        order.setStatus(1);
        // 1.6.将Order写入数据库order表中
        save(order);

        // 2.保存订单详情
        List<OrderDetail> details = buildDetails(order.getId(), items, itemNumMap);
        detailService.saveBatch(details);

        // 3.清理购物车商品
        cartClient.deleteCartItemByIds(itemIds);

        // 4.扣减库存
        try {
            itemClient.deductStock(detailDTOS);
        } catch (Exception e) {
            throw new RuntimeException("库存不足！");
        }

        // 5.发送延迟消息，检测订单支付状态
        rabbitTemplate.convertAndSend(
                MQConstants.DELAY_EXCHANGE_NAME,
                MQConstants.DELAY_ORDER_KEY,
                order.getId(),
                message -> {
                    message.getMessageProperties().setDelay(10000);
                    return message;
                }
        );

        return order.getId();
    }

    /**
     * 处理确认式订单提交，并在同一全局事务中登记幂等记录和创建订单。
     *
     * <p>幂等记录先通过数据库唯一键抢占。抢占成功后才会重新校验地址、
     * 调用现有订单创建事务并保存订单 ID；同一个 userId+Idempotency-Key
     * 的重复请求只读取已完成结果，不能再次进入扣库存和清购物车逻辑。</p>
     *
     * <p>该方法只把新订单置为未支付状态，绝不调用 markOrderPaySuccess、
     * PayClient 或余额扣减接口。现有订单创建内部会按既有事务协调库存扣减，
     * 但 Agent 没有直接的库存写工具。</p>
     */
    @Override
    @GlobalTransactional
    public OrderSubmissionResult submitConfirmedOrder(OrderSubmissionCommand command) {
        Long userId = UserContext.getUser();
        validateConfirmedCommand(command, userId);
        command.setUserId(userId);

        String requestHash;
        try {
            requestHash = OrderSubmissionHash.of(command);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("订单确认参数无法生成摘要");
        }
        if (!requestHash.equals(command.getRequestHash())) {
            throw new BadRequestException("订单确认请求摘要不一致");
        }

        LocalDateTime now = LocalDateTime.now();
        OrderIdempotency newRecord = new OrderIdempotency();
        newRecord.setUserId(userId);
        newRecord.setDraftId(command.getDraftId());
        newRecord.setIdempotencyKey(command.getIdempotencyKey());
        newRecord.setRequestHash(requestHash);
        newRecord.setResultStatus(IDEMPOTENCY_PROCESSING);
        newRecord.setCreatedAt(now);
        newRecord.setUpdatedAt(now);

        // 先读可以快速处理常见的幂等重放；真正的并发安全由唯一键 insertIfAbsent 保证。
        OrderIdempotency existing = orderIdempotencyMapper.selectByUserAndKey(
                userId, command.getIdempotencyKey());
        if (existing != null) {
            return existingResultOrConflict(existing, requestHash);
        }

        int inserted = orderIdempotencyMapper.insertIfAbsent(newRecord);
        if (inserted != 1) {
            // 另一个事务可能在本请求查询之后抢占了同一幂等键；读取其结果而不重复下单。
            existing = orderIdempotencyMapper.selectByUserAndKey(
                    userId, command.getIdempotencyKey());
            if (existing == null) {
                throw new BadRequestException("订单确认幂等记录不可用");
            }
            return existingResultOrConflict(existing, requestHash);
        }

        AddressDTO address = userClient.findAddressById(command.getAddressId());
        if (address == null || address.getId() == null
                || !command.getAddressId().equals(address.getId())) {
            throw new BadRequestException("收货地址不属于当前用户");
        }

        // 复用已有订单事务：它会重新读取商品价格、保存订单明细、扣减库存、清理购物车。
        // 不把 command 中不存在的 totalFee 传给订单服务，订单金额完全由当前商品数据计算。
        OrderFormDTO form = new OrderFormDTO();
        form.setAddressId(command.getAddressId());
        form.setPaymentType(command.getPaymentType());
        form.setDetails(command.getDetails());
        Long orderId = createOrder(form);

        newRecord.setOrderId(orderId);
        newRecord.setResultStatus(IDEMPOTENCY_SUCCEEDED);
        newRecord.setUpdatedAt(LocalDateTime.now());
        orderIdempotencyMapper.updateById(newRecord);

        return submittedResult(orderId);
    }

    @Override
    public void markOrderPaySuccess(Long orderId) {
        Order order = new Order();
        order.setId(orderId);
        order.setStatus(2);
        order.setPayTime(LocalDateTime.now());
        updateById(order);
    }

    @Override
    public void cancelOrder(Long orderId) {
        //标记订单为已关闭，恢复库存
        Order order = getById(orderId);
        if (order == null) {
            throw new BadRequestException("订单不存在");
        }
        order.setStatus(4);
        updateById(order);
        
        // 查询订单所有详情
        List<OrderDetail> details = detailService.lambdaQuery()
            .eq(OrderDetail::getOrderId, orderId)
            .list();
        
        if (details != null && !details.isEmpty()) {
            // 转换为 OrderDetailDTO
            List<OrderDetailDTO> detailDTOS = details.stream()
                .map(detail -> {
                    OrderDetailDTO dto = new OrderDetailDTO();
                    dto.setItemId(detail.getItemId());
                    dto.setNum(detail.getNum());
                    return dto;
                })
                .collect(Collectors.toList());
            
            // 批量恢复库存（按实际购买数量）
            itemClient.restoreStockByDetails(detailDTOS);
        }
    }

    /** 校验确认命令的边界字段；金额和库存不在这里信任，仍由下游重新取得。 */
    private void validateConfirmedCommand(OrderSubmissionCommand command, Long userId) {
        if (userId == null || userId <= 0 || command == null) {
            throw new BadRequestException("订单确认身份或参数无效");
        }
        if (command.getUserId() != null && !userId.equals(command.getUserId())) {
            throw new BadRequestException("订单确认用户不匹配");
        }
        if (command.getDraftId() == null || command.getDraftId().trim().isEmpty()
                || command.getDraftId().length() > 80
                || !command.getDraftId().matches("[A-Za-z0-9._-]+")) {
            throw new BadRequestException("订单草稿标识无效");
        }
        if (command.getIdempotencyKey() == null
                || command.getIdempotencyKey().length() < 8
                || command.getIdempotencyKey().length() > 128
                || !command.getIdempotencyKey().matches("[A-Za-z0-9._:-]+")) {
            throw new BadRequestException("Idempotency-Key 无效");
        }
        if (command.getRequestHash() == null
                || !command.getRequestHash().matches("[0-9a-f]{64}")) {
            throw new BadRequestException("订单确认请求摘要无效");
        }
        if (command.getAddressId() == null || command.getAddressId() <= 0
                || command.getPaymentType() == null
                || command.getPaymentType() < 1 || command.getPaymentType() > 3) {
            throw new BadRequestException("订单地址或支付类型无效");
        }
        validateOrderDetails(command.getDetails());
    }

    /** 现有普通下单和确认式下单共用数量边界，避免重复商品绕过库存检查。 */
    private void validateOrderDetails(List<OrderDetailDTO> details) {
        if (details == null || details.isEmpty() || details.size() > MAX_CONFIRMED_ITEMS) {
            throw new BadRequestException("订单商品明细无效");
        }
        Set<Long> itemIds = new HashSet<>();
        for (OrderDetailDTO detail : details) {
            if (detail == null || detail.getItemId() == null || detail.getItemId() <= 0
                    || detail.getNum() == null || detail.getNum() <= 0
                    || detail.getNum() > MAX_CONFIRMED_QUANTITY
                    || !itemIds.add(detail.getItemId())) {
                throw new BadRequestException("订单商品明细无效");
            }
        }
    }

    /** 处理已完成幂等请求；PROCESSING 不猜测成功，避免重复创建订单。 */
    private OrderSubmissionResult existingResultOrConflict(OrderIdempotency existing,
                                                            String requestHash) {
        if (!Objects.equals(requestHash, existing.getRequestHash())) {
            throw new BadRequestException("IDEMPOTENCY_CONFLICT");
        }
        if (IDEMPOTENCY_SUCCEEDED.equals(existing.getResultStatus())
                && existing.getOrderId() != null) {
            return submittedResult(existing.getOrderId());
        }
        throw new BadRequestException("订单确认正在处理中，请勿重复提交");
    }

    /** 成功提交统一返回未支付状态，防止调用方误把订单创建当成支付完成。 */
    private OrderSubmissionResult submittedResult(Long orderId) {
        OrderSubmissionResult result = new OrderSubmissionResult();
        result.setOrderId(orderId);
        result.setStatus("SUBMITTED");
        result.setPaymentStatus("UNPAID");
        return result;
    }

    private List<OrderDetail> buildDetails(Long orderId, List<ItemDTO> items, Map<Long, Integer> numMap) {
        List<OrderDetail> details = new ArrayList<>(items.size());
        for (ItemDTO item : items) {
            OrderDetail detail = new OrderDetail();
            detail.setName(item.getName());
            detail.setSpec(item.getSpec());
            detail.setPrice(item.getPrice());
            detail.setNum(numMap.get(item.getId()));
            detail.setItemId(item.getId());
            detail.setImage(item.getImage());
            detail.setOrderId(orderId);
            details.add(detail);
        }
        return details;
    }
}
