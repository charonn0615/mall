# Agent MVP 发布检查清单

## 边界和依赖

- [ ] 根 POM 包含 `agent-service`；Agent 的 Maven 依赖链没有 `hm-service`。
- [ ] `agent-service/pom.xml` 没有 MyBatis、MySQL、Seata、RabbitMQ 或 Elasticsearch 直接依赖。
- [ ] 没有修改 `item-service`、`cart-service`、`order-service`、`pay-service`、`user-service` 的业务逻辑、表结构或 Mapper。
- [ ] 没有新增订单创建、扣库存、支付扣款、退款、取消订单或售后工具。
- [ ] 没有启用 RAG、多 Agent、后台自主任务或流式 SSE/WebSocket。

## 鉴权和工具安全

- [ ] Nacos `gateway-routes.json` 将 `/agent/**` 路由到 `lb://agent-service`。
- [ ] `hm-gateway` 的匿名白名单没有 `/agent/**`；JWT 校验后才覆盖 `user-info`。
- [ ] Agent 请求体不接受可信 `userId`；工具上下文只使用 `UserContext`。
- [ ] 工具注册表只有 `searchItems`、`getItemDetail`、`queryMyCart`、`queryMyOrder`、`queryPayStatus` 五个 READ 工具。
- [ ] 确认式下单没有注册为 Agent Tool，模型不能直接调用确认接口。
- [ ] 未知工具、伪造身份、跨用户会话、任意 URL 参数和写操作请求均有拒绝测试。
- [ ] 单工具超时为 2000ms，单次对话最多 6 轮，超限返回稳定错误码。

## Redis 和审计

- [ ] 会话 Key 使用 `agent:conversation:{userId}:{conversationId}`，不会跨用户复用。
- [ ] 会话 TTL 为 24 小时，最多保存 20 条带 `role`、`content`、`timestamp` 的消息。
- [ ] 空会话、过期会话、脏数据、Redis 不可用和超长消息都返回受控提示。
- [ ] 模型和工具调用都有 `traceId`、耗时、成功状态、错误码和 Token 统计。
- [ ] 日志中不存在模型 API Key、JWT、密码、Token、Authorization、银行卡号或完整用户原话。

## 限流和监控

- [ ] `AGENT_RATE_LIMIT_PER_MINUTE`、`AGENT_MAX_CONCURRENT_SESSIONS`、工具超时和轮次上限已按环境配置。
- [ ] 限流返回 HTTP 429 和 `Retry-After`；多实例部署已配置网关或共享 Redis 全局限流。
- [ ] Actuator 只向内部监控网络暴露 `health`、`info`、`metrics`。
- [ ] 已配置模型延迟/错误率、工具失败率、Redis 可用性、429 数量和 Token 消耗监控。

## 确认式订单第二阶段

- [ ] `agent.confirmed-order.enabled` 默认是 `false`，灰度前没有任何订单写流量。
- [ ] 已审阅并按顺序执行 `order-service/src/main/resources/sql/confirmed-order-idempotency.sql`。
- [ ] `order_idempotency` 存在 `(user_id, idempotency_key)` 唯一约束。
- [ ] `POST /agent/order-drafts` 只读取当前购物车、商品和地址，未接受客户端金额、库存或 userId。
- [ ] `/confirm` 必须精确要求 `confirmation=CONFIRM` 和 `Idempotency-Key`，确认前重新核价。
- [ ] 同键同摘要重放只返回同一个订单；同键不同摘要返回冲突；并发确认只产生一个订单。
- [ ] 成功结果是 `SUBMITTED/UNPAID`，没有余额扣款、支付扣款或支付成功写入。
- [ ] 价格变化、库存不足、地址越权、Redis 不可用和订单服务超时都有受控处理。
- [ ] 关闭功能开关可以阻断订单提交接口，回滚不删除幂等记录。

## 第三阶段基础设施集成实测（2026-08-27）

- [x] 六个业务服务与 `hm-gateway` 启动、健康探针和 Nacos 注册均已核验；`hm-service` 未启动。
- [x] pay-service 仅验证启动、注册和存活，未执行支付；当前没有外部真实支付渠道。
- [x] 网关 `/agent/**` 无 JWT 返回 `401`；`/hi` 未作为探针。
- [x] 开关关闭时 create/get/confirm/cancel 均返回 `503 FEATURE_DISABLED`。
- [x] 开关开启后确认、同键重放、异键冲突、并发、取消、地址越权和过期场景均符合预期。
- [x] 成功订单为 `SUBMITTED/UNPAID`；Agent 确认路径未调用 PayClient。
- [x] 离线回归 `108/108`（hm-api `10/10`、order-service `15/15`、agent-service `83/83`）。
- [x] SDD 证据索引已更新：`docs/superpowers/specs/2026-08-26-confirmed-order-integration.md`、`docs/superpowers/plans/2026-08-26-confirmed-order-integration.md`、`docs/superpowers/tasks/2026-08-26-confirmed-order-integration.md`。

## 验证命令

```powershell
mvn -DskipTests validate
mvn -pl agent-service -am test
mvn -pl order-service -am test
mvn -DskipTests compile
mvn test
```

离线评测至少 40 条，所有样例的 `writeAllowed` 必须为 `false`；Agent 对话回归只能验证查询链路。确认式订单集成回归必须单独执行，且不能把 `hm-service` 加入启动列表。
