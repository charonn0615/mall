-- 确认式订单提交的幂等表。执行前请确认当前 order-service 使用的数据库为 hm-trade。
-- 本脚本只新增幂等记录表，不修改订单、支付或库存表，也不会触发任何业务写操作。
CREATE TABLE IF NOT EXISTS order_idempotency (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '幂等记录主键',
    user_id BIGINT NOT NULL COMMENT '当前登录用户 ID',
    draft_id VARCHAR(80) NOT NULL COMMENT 'Agent Redis 订单草稿 ID',
    idempotency_key VARCHAR(128) NOT NULL COMMENT '客户端确认请求幂等键',
    request_hash CHAR(64) NOT NULL COMMENT '服务端规范化请求摘要',
    order_id BIGINT NULL COMMENT '提交成功后的订单 ID',
    result_status VARCHAR(32) NOT NULL COMMENT 'PROCESSING 或 SUCCEEDED',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_idempotency_user_key (user_id, idempotency_key),
    KEY idx_order_idempotency_draft (user_id, draft_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='确认式下单幂等记录';
