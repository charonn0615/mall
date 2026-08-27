# 确认式订单草稿运行手册

## 1. 适用范围

本手册适用于微服务版本的确认式订单第二、三阶段。`hm-service` 单体模块只作参考，
不启动、不修改、不参与数据库迁移或回归。当前实现不包含 RAG、多 Agent、流式响应、
支付扣款、退款和订单取消。

订单草稿由 `agent-service` 保存为短期 Redis 快照，真正的订单写入由
`order-service` 的 `POST /orders/confirmed-submissions` 负责。模型没有确认工具，
用户必须通过独立 HTTP 请求完成确认。

## 2. 开关与配置

默认配置：

```yaml
agent:
  confirmed-order-enabled: false
  order-draft-ttl-seconds: 1800
  order-draft-max-items: 50
  order-draft-max-quantity: 99
  order-draft-confirmation-lock-seconds: 120
```

对应环境变量为 `AGENT_CONFIRMED_ORDER_ENABLED`、
`AGENT_ORDER_DRAFT_TTL_SECONDS`、`AGENT_ORDER_DRAFT_MAX_ITEMS`、
`AGENT_ORDER_DRAFT_MAX_QUANTITY` 和
`AGENT_ORDER_DRAFT_CONFIRMATION_LOCK_SECONDS`。

开关关闭时，四个草稿接口返回 `FEATURE_DISABLED`，不会调用订单写接口。开启前必须
确认 Redis、MySQL、Nacos、网关、用户、商品、购物车、订单和必要的消息基础设施均已
按当前环境启动；本地基础设施关闭时只允许执行静态检查和 `-DskipTests compile`。

## 3. 数据库迁移

迁移文件：

```text
order-service/src/main/resources/sql/confirmed-order-idempotency.sql
```

执行顺序：

1. 备份 `hm-trade` 数据库。
2. 确认脚本只新增 `order_idempotency` 表，没有 `UPDATE` 订单、支付或库存表的语句。
3. 在目标 `hm-trade` 数据库执行脚本。
4. 检查唯一索引 `uk_order_idempotency_user_key(user_id, idempotency_key)`。
5. 部署 order-service 后确认 Mapper XML 已加载，再部署 agent-service。
6. 在开关保持 false 的情况下完成健康检查和只读回归。

本次集成验证已执行上述迁移；`order_idempotency` 表及唯一索引已通过 MySQL 查询确认存在。后续测试未执行手工 UPDATE/DELETE 订单、支付或库存数据。

## 4. 正常请求流程

```text
用户 JWT
  ↓ 网关校验并透传 user-info
POST /agent/order-drafts
  ↓ 读取当前购物车、商品和地址，保存 30 分钟 Redis 草稿
WAITING_CONFIRM
  ↓ 用户独立提交 confirmation=CONFIRM + Idempotency-Key
确认前重新读取价格、上下架、库存和地址归属
  ↓
POST /orders/confirmed-submissions
  ↓ 数据库唯一幂等 + 订单事务
SUBMITTED / UNPAID
```

草稿 Redis Key：

```text
agent:order-draft:{userId}:{draftId}
```

确认锁 Key：

```text
agent:order-draft:lock:{userId}:{draftId}
```

Redis 锁只用于短时间并发保护；数据库唯一约束才是防重复订单的最终依据。

## 5. 请求约束

创建草稿允许的请求字段：`conversationId`、`source=CART`、可选 `itemIds`、
`addressId` 和 `paymentType`。以下字段一律拒绝或忽略：`userId`、数量、单价、
总金额、库存、支付成功标记和任意 URL。

确认请求必须满足：

- JSON 中 `confirmation` 精确等于 `CONFIRM`。
- Header 中 `Idempotency-Key` 为 8～128 个安全字符。
- 用户身份来自 `UserContext`，不能来自请求体。
- 服务端根据草稿明细重新生成 `requestHash`，订单服务再次计算并比较。
- 返回 `SUBMITTED/UNPAID` 才表示订单已创建；任何超时都不能推断为失败或成功。

## 6. 故障处理

| 现象 | 处理方式 |
|---|---|
| `FEATURE_DISABLED` | 保持开关关闭，确认部署配置和灰度策略，不重试写请求 |
| `PRICE_CHANGED` | 让用户重新查看新草稿，不覆盖原草稿金额 |
| `STOCK_CHANGED` | 提示库存变化，不手工扣减或恢复库存 |
| `ADDRESS_NOT_OWNED` | 拒绝请求，检查当前 JWT 和地址归属，不读取其他用户地址 |
| `DRAFT_CONCURRENT` | 等待当前确认请求结束后，用同一幂等键重试 |
| `IDEMPOTENCY_CONFLICT` | 生成新的幂等键，不修改原幂等记录 |
| `ORDER_CREATE_FAILED` | 先查订单和幂等表，再决定是否用同一键重试，不能猜测结果 |
| Redis 不可用 | 不降级到跨用户内存或直接调用订单写接口 |

## 7. 回滚

1. 将 `AGENT_CONFIRMED_ORDER_ENABLED` 设置为 `false`，等待配置刷新。
2. 观察确认提交请求是否降为零，保留 traceId、幂等记录和订单服务日志。
3. 不删除 `order_idempotency` 表和历史记录，不手工修改订单支付状态。
4. 已经 `SUBMITTED/UNPAID` 的订单交由现有支付流程处理；Agent 不自动退款或取消。
5. 若发现重复订单、金额错误、跨用户访问或支付边界异常，暂停第二阶段部署并保留现场数据。

## 8. 第三阶段实测记录（2026-08-27）

- [x] 启动顺序：`user-service(8086) → item-service(8081) → cart-service(8082) → order-service(8084) → pay-service(8085) → agent-service(8087) → hm-gateway(8080)`；`hm-service` 未启动。
- [x] 六个业务服务与网关均完成端口存活和 Nacos 注册核验；pay-service 仅验证启动、注册和 `/v2/api-docs`，未执行支付。
- [x] 网关无 JWT 的有效 Agent 探针返回 `401`；`/hi` 不作为探针，因为当前无对应路由。
- [x] 开关关闭时 create/get/confirm/cancel 四个接口均返回 `503 FEATURE_DISABLED`。
- [x] 开关临时开启后完成确认、同键重放、异键冲突、并发、取消、S8 地址隔离和 S14 过期验证；成功订单保持 `SUBMITTED/UNPAID`。
- [x] 关闭开关并恢复默认 TTL 后，离线回归为 `108/108`（hm-api `10/10`、order-service `15/15`、agent-service `83/83`）。

支付边界：当前未接入外部真实支付渠道；Agent 确认路径未调用 PayClient，成功订单保持 `UNPAID`。order-service 的既有未支付订单延迟检查逻辑仍可能查询内部 pay-service，不能将“Agent 路径未调用”表述为整个系统进程零 pay-service 请求。

## 9. 上线前验证清单

- [x] 基础设施已启动且连接配置正确。
- [x] 幂等表迁移完成，唯一索引存在。
- [x] `hm-service` 未启动，微服务路由没有指向单体模块。
- [x] 开关关闭时四个草稿接口均不触发订单写接口。
- [x] 价格、库存、地址变化会阻断确认。
- [x] 同键重放返回同一个订单，不产生第二次库存扣减。
- [x] 确认成功结果为 `SUBMITTED/UNPAID`，Agent 未调用支付客户端。
- [x] 回滚只需要关闭开关，不需要删除数据或回滚支付状态。
