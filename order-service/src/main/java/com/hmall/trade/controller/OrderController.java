package com.hmall.trade.controller;

import com.hmall.api.dto.OrderFormDTO;
import com.hmall.api.dto.OrderSubmissionCommand;
import com.hmall.api.dto.OrderSubmissionResult;
import com.hmall.common.utils.BeanUtils;
import com.hmall.trade.domain.po.Order;
import com.hmall.trade.domain.vo.OrderVO;
import com.hmall.trade.service.IOrderService;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiImplicitParam;
import io.swagger.annotations.ApiOperation;
import lombok.RequiredArgsConstructor;
import org.apache.ibatis.annotations.Param;
import org.springframework.web.bind.annotation.*;

@Api(tags = "订单管理接口")
@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class OrderController {
    private final IOrderService orderService;

    @ApiOperation("根据id查询订单")
    @GetMapping("{id}")
    public OrderVO queryOrderById(@Param ("订单id")@PathVariable("id") Long orderId) {
        return BeanUtils.copyBean(orderService.getById(orderId), OrderVO.class);
    }

    @ApiOperation("创建订单")
    @PostMapping
    public Long createOrder(@RequestBody OrderFormDTO orderFormDTO){
        return orderService.createOrder(orderFormDTO);
    }

    /**
     * 确认式订单提交专用入口。
     *
     * <p>幂等键必须来自请求头而不是模型生成的 JSON 字段，Controller
     * 会覆盖 body 中同名字段。服务层随后从 UserContext 取得真实用户，
     * 再做地址、商品、库存和请求摘要校验。</p>
     */
    @ApiOperation("提交已明确确认的订单")
    @PostMapping("/confirmed-submissions")
    public OrderSubmissionResult submitConfirmedOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody OrderSubmissionCommand command) {
        command.setIdempotencyKey(idempotencyKey);
        return orderService.submitConfirmedOrder(command);
    }

    @ApiOperation("标记订单已支付")
    @ApiImplicitParam(name = "orderId", value = "订单id", paramType = "path")
    @PutMapping("/{orderId}")
    public void markOrderPaySuccess(@PathVariable("orderId") Long orderId) {
        orderService.markOrderPaySuccess(orderId);
    }
}
