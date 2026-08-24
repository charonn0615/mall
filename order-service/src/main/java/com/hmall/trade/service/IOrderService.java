package com.hmall.trade.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmall.api.dto.OrderFormDTO;
import com.hmall.api.dto.OrderSubmissionCommand;
import com.hmall.api.dto.OrderSubmissionResult;
import com.hmall.trade.domain.po.Order;


/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2023-05-05
 */
public interface IOrderService extends IService<Order> {

    Long createOrder(OrderFormDTO orderFormDTO);

    /**
     * 处理带显式确认和幂等键的订单提交。
     *
     * <p>该方法与支付成功标记完全分离：返回 SUBMITTED/UNPAID 时只代表
     * 订单已经创建，不能据此修改支付状态。</p>
     */
    OrderSubmissionResult submitConfirmedOrder(OrderSubmissionCommand command);

    void markOrderPaySuccess(Long orderId);

    void cancelOrder(Long orderId);
}
