package com.hmall.trade.constants;

/**
 * ClassName: MQConstants
 * Package: com.hmall.trade
 * Description:
 *
 * @Author charon
 * @Create 2026/4/21 16:45
 * @Version 1.0
 */
public interface MQConstants {
    String DELAY_EXCHANGE_NAME = "order.delay.direct";
    String DELAY_ORDER_QUEUE_NAME = "order.delay.order.queue";
    String DELAY_ORDER_KEY = "delay.order.query";
}
