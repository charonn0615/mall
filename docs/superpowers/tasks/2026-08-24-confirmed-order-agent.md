# 确认式下单 Agent 第二阶段任务清单

**状态：** In progress
**前置：** 只读 Agent MVP Task 1–8 已完成；本任务清单不表示本阶段代码已经实现。  
**执行边界：** 当前不启动微服务、Redis 或 MySQL；不执行测试；不修改 `hm-service`。

## 任务依赖图

```text
T1 规格与契约
 ├──> T2 Redis 草稿
 ├──> T3 只读快照契约
 └──> T4 订单幂等提交
       └──> T5 Agent 草稿 API
             └──> T6 集成、回滚与上线
```

## T1：规格与契约冻结

- [x] 阅读并评审 `docs/superpowers/specs/2026-08-24-confirmed-order-agent.md`。
- [x] 确认状态只允许 `DRAFT`、`WAITING_CONFIRM`、`SUBMITTED`、`CANCELLED`、`EXPIRED`。
- [x] 确认 `confirmation=CONFIRM` 和 `Idempotency-Key` 是确认入口的硬条件。
- [x] 确认五个现有只读工具不增加 `confirmOrderDraft` 写工具。
- [x] 确认不复用 `OrderClient.markOrderPaySuccess`，不调用支付扣款接口。
- [x] 完成文档静态检查和 `git diff --check`。

## T2：Redis 订单草稿

- [x] 创建 `OrderDraft`、`OrderDraftStatus`、`OrderDraftKey`、`OrderDraftService`、`DraftPricingSnapshot` 和受控异常类。
- [x] 使用 `agent:order-draft:{userId}:{draftId}`，默认 TTL 1800 秒。
- [x] 保存商品、地址、金额、版本和快照摘要，不保存客户端可覆盖的价格字段作为可信输入。
- [x] 实现读取、创建、确认前锁定、取消和过期状态转换。
- [x] 使用 CAS 或 Lua 保证并发确认只有一个请求能推进状态。
- [x] 编写用户隔离、TTL、状态冲突、并发和数据不可篡改单元测试（`OrderDraftServiceTest`）；代码已交付，执行待 `mvn test` 验证。

## T3：确认前只读快照

- [x] 给 `UserClient` 增加 `GET /addresses/{addressId}` 只读契约和共享 `AddressDTO`。
- [x] 复用购物车、商品查询契约取得当前用户商品与数量。
- [x] 定义 `OrderSubmissionCommand` 和 `OrderSubmissionResult`，禁止传入支付成功标志。
- [x] 实现创建草稿时的商品/购物车/地址快照。
- [x] 实现确认时的价格、上下架、库存和地址归属重新校验。
- [x] 验证 Feign 请求不包含任意 URL、SQL、密码、JWT 或完整支付信息。

## T4：订单服务幂等提交

- [x] 创建订单幂等实体、Mapper、XML 和 `confirmed-order-idempotency.sql`。
- [x] 增加专用 `POST /orders/confirmed-submissions`，不改变支付成功接口语义。
- [x] 增加 `(user_id, idempotency_key)` 唯一约束和请求摘要冲突检查。
- [x] 在事务内执行订单、明细、库存和购物车相关写入；失败不得返回伪造订单 ID。
- [x] 编写首次提交、同键重放、同键冲突、并发、价格变化、库存不足、地址越权和回滚测试（`OrderServiceImplTest` + `OrderSubmissionHashTest`）；代码已交付，执行待 `mvn test` 验证。
- [x] 确认该流程没有余额扣款、支付扣款或支付成功写入。

## T5：Agent 草稿 API

- [x] 创建草稿请求、响应、确认请求、确认响应 DTO。
- [x] 实现创建、查询、确认、取消四个接口。
- [x] 所有接口从 `UserContext` 获取 userId，不信任请求体或模型提供的 userId。
- [x] 确认接口校验精确确认语义、幂等键、状态、TTL、归属和重新核价结果。
- [x] 增加 `agent.confirmed-order.enabled=false`，关闭时不触发订单写接口。
- [x] 审计记录包含草稿、幂等键哈希、状态转换、核价结果、订单 ID 和 traceId（`AgentAuditRecord`/`AgentAuditService`/Controller 接入，幂等键只记录 SHA-256 哈希）。
- [x] 编写鉴权、越权、过期、价格变化、库存不足、重复确认和支付隔离测试（`AgentOrderDraftControllerTest` + `OrderSnapshotServiceTest`）；代码已交付，执行待 `mvn test` 验证。

## T6：集成、回滚与上线

- [x] 编写 `docs/agent/confirmed-order-operations.md`，记录启动顺序和数据库迁移顺序。
- [x] 仅在用户明确启动基础设施后执行集成测试；本轮已按授权连接并完成验证，未启动 `hm-service`。
- [x] 验证同键只产生一个订单、不同请求冲突、并发确认单成功、提交结果为 `SUBMITTED/UNPAID`。
- [x] 验证关闭功能开关可以阻断所有确认写入。
- [x] 更新 Agent README 和 release checklist。
- [x] 保留 `hm-service` 清洁状态，完成 `git diff --check` 和最终修改清单。

## 阶段验收门槛

- [ ] 没有模型自动确认或自动下单路径。
- [ ] 没有 Agent 支付扣款、退款、库存修改或支付状态写入路径。
- [ ] 没有跨用户草稿读取/确认路径。
- [ ] 没有信任客户端金额、价格、库存、地址归属或支付状态的路径。
- [ ] 没有修改 `hm-service/**`。
- [x] 在基础设施开启期间完成本轮集成实测；当前文档明确记录了运行边界、支付隔离和 `hm-service` 不启动约束。
