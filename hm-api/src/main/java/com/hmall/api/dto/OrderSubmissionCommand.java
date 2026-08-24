package com.hmall.api.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 确认式下单的内部服务命令。
 *
 * <p>该命令不是现有公开 OrderFormDTO 的替代品，而是专门给确认式流程
 * 使用的边界对象。它携带草稿 ID 和幂等信息，让 order-service 能够把一次
 * Agent 确认请求与数据库幂等记录绑定起来。</p>
 *
 * <p>命令故意没有 totalFee、unitPrice、stock 或 paymentSuccess 字段。
 * 金额、库存和支付状态必须由订单/支付服务根据当前数据决定，不能信任
 * Agent、浏览器或大模型传来的快照。</p>
 */
@Data
public class OrderSubmissionCommand {

    /** 当前登录用户，由服务端 UserContext 填充，不接受模型提供的值。 */
    private Long userId;

    /** Agent Redis 草稿 ID，用于关联展示快照和最终提交。 */
    private String draftId;

    /** HTTP Idempotency-Key 的规范化值，不能只依赖 draftId 去重。 */
    private String idempotencyKey;

    /** 服务端根据命令关键字段计算的摘要，用于检测同一幂等键被改写。 */
    private String requestHash;

    /** 收货地址 ID，order-service 仍需重新校验当前用户归属。 */
    private Long addressId;

    /** 项目定义的支付类型枚举；此字段只表示后续支付方式，不触发扣款。 */
    private Integer paymentType;

    /** 商品 ID 和购买数量；商品价格不从命令中传入。 */
    private List<OrderDetailDTO> details = new ArrayList<>();
}
