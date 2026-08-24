package com.hmall.trade.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmall.trade.domain.po.OrderIdempotency;
import org.apache.ibatis.annotations.Param;

/**
 * 订单幂等记录 Mapper。
 *
 * <p>insertIfAbsent 使用数据库唯一索引完成并发仲裁，避免先查询再插入
 * 的 TOCTOU 竞态。返回 1 表示当前事务创建了幂等记录，返回 0 表示已有
 * 请求占用了同一用户和幂等键。</p>
 */
public interface OrderIdempotencyMapper extends BaseMapper<OrderIdempotency> {

    OrderIdempotency selectByUserAndKey(@Param("userId") Long userId,
                                        @Param("idempotencyKey") String idempotencyKey);

    int insertIfAbsent(OrderIdempotency record);
}
