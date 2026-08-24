package com.hmall.trade.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 确认式订单提交的数据库幂等记录。
 *
 * <p>Redis 草稿锁只能减少短时间并发，不能承担最终幂等责任。该记录依赖
 * 数据库的 (user_id, idempotency_key) 唯一约束，保存请求摘要和订单结果，
 * 让重复确认可以返回同一个订单，而不会再次创建订单或扣库存。</p>
 */
@Data
@TableName("order_idempotency")
public class OrderIdempotency implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    @TableField("draft_id")
    private String draftId;

    @TableField("idempotency_key")
    private String idempotencyKey;

    @TableField("request_hash")
    private String requestHash;

    @TableField("order_id")
    private Long orderId;

    @TableField("result_status")
    private String resultStatus;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
