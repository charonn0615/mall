package com.hmall.agent.orderdraft;

/**
 * 订单草稿的服务端状态。
 *
 * <p>这个枚举只描述 Agent 草稿，不描述订单支付状态。尤其是
 * {@link #SUBMITTED} 只表示订单服务已经接受提交，不能被解释成已支付。
 * 支付成功仍由独立支付链路产生，Agent 不拥有改变支付状态的能力。</p>
 */
public enum OrderDraftStatus {

    /** 草稿对象已经创建，但尚未完成快照校验；当前实现会尽快跳过该瞬态。 */
    DRAFT,

    /** 草稿已完成快照校验，正在等待用户通过独立接口明确确认。 */
    WAITING_CONFIRM,

    /** 用户确认成功且订单服务返回了订单 ID；该状态不可回退。 */
    SUBMITTED,

    /** 用户主动取消尚未提交的草稿。 */
    CANCELLED,

    /** 草稿 TTL 到期，不能再用于确认。 */
    EXPIRED
}
