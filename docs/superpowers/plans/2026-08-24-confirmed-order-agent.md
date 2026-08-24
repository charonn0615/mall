# 确认式下单 Agent 第二阶段实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (recommended) or superpowers:subagent-driven-development to implement this plan task-by-task.

**Goal:** 在只读 Agent MVP 稳定后，新增带用户明确确认、服务端重新核价、订单幂等和支付隔离的订单草稿流程。当前提交只生成规格、计划和任务文档，不执行本计划中的代码改造。

**Architecture:** `agent-service` 只管理面向用户的草稿和确认入口；`hm-api` 提供严格类型化的跨服务契约；`user-service`、`item-service`、`cart-service` 提供确认前只读校验；`order-service` 在数据库事务内完成最终订单写入和幂等记录。Agent 不直接访问任何数据库，不调用支付扣款，不修改 `hm-service`。

**Tech Stack:** Java 11、Spring Boot 2.7.12、Spring Cloud OpenFeign、Spring Data Redis、MyBatis-Plus、MySQL、Nacos、现有网关 JWT 和现有订单/库存事务机制。

---

## 前置条件与执行边界

1. 先完成并评审 `docs/superpowers/specs/2026-08-24-confirmed-order-agent.md`；规格中的状态机、幂等语义和支付边界不得被实现任务自行放宽。
2. 当前用户已明确所有微服务、Redis 和 MySQL 均未启动，因此本轮不执行 Maven 测试、集成测试、数据库迁移、Redis 写入或服务启动。
3. 后续执行本计划时，单元测试必须使用 Mock/Fake，不得因为本地没有基础设施而跳过安全断言；只有显式启动 Nacos、Redis、MySQL 及相关服务后，才执行集成测试。
4. `hm-service/**` 是只读参考目录，不得出现在任何修改列表、Maven 模块调整或测试启动列表中。
5. 不得复用现有 `OrderClient.markOrderPaySuccess(Long orderId)` 作为下单入口；它代表支付成功写入，属于本计划禁止的支付状态操作。
6. 不得直接把现有 `POST /orders` 当作安全完成方案。订单服务必须先增加带幂等键、用户校验、服务端核价和事务边界的专用提交契约。

## 目标文件总览

### 本阶段先生成的文档

- `docs/superpowers/specs/2026-08-24-confirmed-order-agent.md`
- `docs/superpowers/plans/2026-08-24-confirmed-order-agent.md`
- `docs/superpowers/tasks/2026-08-24-confirmed-order-agent.md`

### 后续实现会新增的文件

- `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraft.java`
- `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftStatus.java`
- `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftKey.java`
- `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftService.java`
- `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftException.java`
- `agent-service/src/main/java/com/hmall/agent/orderdraft/DraftPricingSnapshot.java`
- `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftCreateRequest.java`
- `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftResponse.java`
- `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftConfirmRequest.java`
- `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftConfirmResponse.java`
- `agent-service/src/main/java/com/hmall/agent/controller/AgentOrderDraftController.java`
- `agent-service/src/test/java/com/hmall/agent/orderdraft/OrderDraftServiceTest.java`
- `agent-service/src/test/java/com/hmall/agent/controller/AgentOrderDraftControllerTest.java`

### 后续实现会修改的文件

- `agent-service/src/main/java/com/hmall/agent/config/AgentProperties.java`
- `agent-service/src/main/resources/application.yaml`
- `agent-service/src/main/java/com/hmall/agent/audit/AgentAuditRecord.java`
- `agent-service/src/main/java/com/hmall/agent/audit/AgentAuditService.java`
- `hm-api/src/main/java/com/hmall/api/client/UserClient.java`
- `hm-api/src/main/java/com/hmall/api/client/OrderClient.java`
- `hm-api/src/main/java/com/hmall/api/dto/AddressDTO.java`
- `hm-api/src/main/java/com/hmall/api/dto/OrderSubmissionCommand.java`
- `hm-api/src/main/java/com/hmall/api/dto/OrderSubmissionResult.java`
- `order-service/src/main/java/com/hmall/trade/controller/OrderController.java`
- `order-service/src/main/java/com/hmall/trade/service/IOrderService.java`
- `order-service/src/main/java/com/hmall/trade/service/impl/OrderServiceImpl.java`

### 后续实现会新增的订单幂等文件

- `order-service/src/main/java/com/hmall/trade/domain/po/OrderIdempotency.java`
- `order-service/src/main/java/com/hmall/trade/mapper/OrderIdempotencyMapper.java`
- `order-service/src/main/resources/mapper/OrderIdempotencyMapper.xml`
- `order-service/src/main/resources/sql/confirmed-order-idempotency.sql`
- `order-service/src/test/java/com/hmall/trade/service/ConfirmedOrderSubmissionTest.java`

## Task 1: 固定规格、接口契约和禁止复用的旧接口

**Files:**

- Create: `docs/superpowers/specs/2026-08-24-confirmed-order-agent.md`
- Create: `docs/superpowers/plans/2026-08-24-confirmed-order-agent.md`
- Create: `docs/superpowers/tasks/2026-08-24-confirmed-order-agent.md`

**Step 1: 固定状态机和 HTTP 契约**

把 `DRAFT → WAITING_CONFIRM → SUBMITTED/CANCELLED/EXPIRED`、四个草稿接口、请求字段和错误码写入 spec。明确 `POST /agent/order-drafts/{draftId}/confirm` 必须拥有 `confirmation=CONFIRM` 和 `Idempotency-Key`。

**Step 2: 固定可信数据来源**

把用户 ID、价格、数量、库存、地址归属、金额和订单状态的来源分别写清：用户 ID 来自 `UserContext`，价格/库存来自确认前下游重查，地址由 `user-service` 校验，金额由订单服务计算。

**Step 3: 固定支付边界**

在文档和未来工具注册规则中明确不增加 `confirmOrderDraft` Agent Tool，不调用 `markOrderPaySuccess`，成功结果固定为 `SUBMITTED/UNPAID`。

**Step 4: 文档静态检查**

运行：

```powershell
$placeholderPattern = '\x54\x42\x44|\x54\x4f\x44\x4f'
rg -n $placeholderPattern docs/superpowers/specs/2026-08-24-confirmed-order-agent.md docs/superpowers/plans/2026-08-24-confirmed-order-agent.md docs/superpowers/tasks/2026-08-24-confirmed-order-agent.md
git diff --check
```

预期：第一条命令无输出；第二条命令无空白错误。该检查只验证文档，不启动任何服务。

## Task 2: 实现 Redis 订单草稿存储和状态转换

**Files:**

- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraft.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftStatus.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftKey.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftService.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderDraftException.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/DraftPricingSnapshot.java`
- Modify: `agent-service/src/main/java/com/hmall/agent/config/AgentProperties.java`
- Modify: `agent-service/src/main/resources/application.yaml`
- Test: `agent-service/src/test/java/com/hmall/agent/orderdraft/OrderDraftServiceTest.java`

**Step 1: 建立不可变草稿模型**

草稿必须保存 `draftId`、`userId`、`conversationId`、状态、商品快照、地址快照、服务端计算金额、支付类型、创建时间、到期时间、版本和快照摘要。商品快照中的金额使用分为单位，数量必须为正整数并受配置的单草稿最大数量限制。

**Step 2: 固定 Redis key 和 TTL**

使用 `agent:order-draft:{userId}:{draftId}`。默认 TTL 1800 秒，配置项名称为 `agent.order-draft-ttl-seconds`，启动时拒绝小于 60 秒或大于 7200 秒的配置。读取和写入都从认证上下文获得 userId，不能使用模型参数。

**Step 3: 实现原子状态转换**

创建后状态为 `WAITING_CONFIRM`；确认只接受 `WAITING_CONFIRM`；取消只接受 `DRAFT` 或 `WAITING_CONFIRM`；读取到过期时间后返回 `DRAFT_EXPIRED`。使用版本字段或 Redis CAS/Lua 脚本避免两个并发确认都通过本地检查。

**Step 4: 编写离线单元测试**

使用 `StringRedisTemplate` mock 或内存 fake，覆盖：用户隔离、TTL、过期、重复取消、重复确认、并发确认只允许一个状态转换、金额和数量不可由更新请求覆盖。测试命令：

```powershell
mvn -pl agent-service -am -Dtest=OrderDraftServiceTest test
```

该命令只允许在测试 profile 已替换 Redis/Nacos/模型后执行；没有基础设施时不得改用真实连接地址。

## Task 3: 增加确认前只读快照和服务间契约

**Files:**

- Modify: `hm-api/src/main/java/com/hmall/api/client/UserClient.java`
- Modify: `hm-api/src/main/java/com/hmall/api/client/ItemClient.java`
- Modify: `hm-api/src/main/java/com/hmall/api/client/CartClient.java`
- Create: `hm-api/src/main/java/com/hmall/api/dto/AddressDTO.java`
- Create: `hm-api/src/main/java/com/hmall/api/dto/OrderSubmissionCommand.java`
- Create: `hm-api/src/main/java/com/hmall/api/dto/OrderSubmissionResult.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orderdraft/OrderSnapshotService.java`
- Create: `agent-service/src/test/java/com/hmall/agent/orderdraft/OrderSnapshotServiceTest.java`

**Step 1: 增加地址只读方法**

在 `UserClient` 增加 `GET /addresses/{addressId}` 的 `AddressDTO findAddressById(Long addressId)`。下游已有当前用户归属检查，Agent 只把 2xx 结果作为当前用户地址快照；403/404 映射为 `ADDRESS_NOT_OWNED`。

**Step 2: 定义商品和购物车查询输入**

只复用已有 GET 查询契约；不在 `ItemClient`、`CartClient` 或 `UserClient` 增加写方法。草稿创建时根据当前用户购物车取得商品 ID 与数量，再通过商品查询得到当前单价、上下架和库存字段；请求传入的价格和数量不得覆盖查询结果。

**Step 3: 定义专用订单提交命令**

`OrderSubmissionCommand` 至少包含 `userId`、`draftId`、`idempotencyKey`、`requestHash`、`addressId`、`paymentType` 和商品明细；`OrderSubmissionResult` 至少包含 `orderId`、`status`、`paymentStatus`。这两个 DTO 只表达服务间命令和结果，不允许出现“已支付”标志供 Agent 传入。

**Step 4: 编写 Feign 契约测试**

用 MockWebServer/WireMock 验证地址路径、用户头透传、订单提交请求头中的 `Idempotency-Key` 和 JSON 字段。测试断言不会调用 `PUT /orders/{orderId}`、余额扣款或库存恢复接口。

## Task 4: 为 order-service 增加安全的幂等订单提交边界

**Files:**

- Modify: `order-service/src/main/java/com/hmall/trade/controller/OrderController.java`
- Modify: `order-service/src/main/java/com/hmall/trade/service/IOrderService.java`
- Modify: `order-service/src/main/java/com/hmall/trade/service/impl/OrderServiceImpl.java`
- Create: `order-service/src/main/java/com/hmall/trade/domain/po/OrderIdempotency.java`
- Create: `order-service/src/main/java/com/hmall/trade/mapper/OrderIdempotencyMapper.java`
- Create: `order-service/src/main/resources/mapper/OrderIdempotencyMapper.xml`
- Create: `order-service/src/main/resources/sql/confirmed-order-idempotency.sql`
- Test: `order-service/src/test/java/com/hmall/trade/service/ConfirmedOrderSubmissionTest.java`

**Step 1: 增加专用内部提交接口**

增加明确命名的 `POST /orders/confirmed-submissions`，只接受 `OrderSubmissionCommand` 和 `Idempotency-Key`。该接口不改变现有支付成功 `PUT /orders/{orderId}` 的含义，也不把旧的公开 `createOrder(OrderFormDTO)` 直接暴露给 Agent。

**Step 2: 在事务内处理幂等记录**

新增幂等表和 `(user_id, idempotency_key)` 唯一约束。使用 `requestHash` 检测同一幂等键的请求内容是否变化；相同请求返回原订单结果，不同草稿或不同明细返回 `IDEMPOTENCY_CONFLICT`。

**Step 3: 重新验证业务数据**

订单服务不得信任 Agent 的 `totalFee`。在现有订单创建逻辑之前重新校验当前用户、商品价格、商品可售状态、库存、地址归属和支付类型，并由服务端重新计算订单金额。校验失败不得写入订单或将草稿标记为已提交。

**Step 4: 处理事务与失败**

让订单、订单明细、库存扣减和购物车清理遵守现有事务设计；异常时幂等记录必须保存可重试的失败状态或明确的处理中状态，不能返回伪造订单 ID。任何支付调用都不放入该接口。

**Step 5: 编写订单服务单元测试**

覆盖首次提交、同键同请求重放、同键不同请求冲突、并发提交、库存不足、价格变化、地址越权、事务回滚和未触发支付扣款。测试命令：

```powershell
mvn -pl order-service -am -Dtest=ConfirmedOrderSubmissionTest test
```

## Task 5: 暴露 Agent 草稿 API，并保持模型只读工具边界

**Files:**

- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftCreateRequest.java`
- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftResponse.java`
- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftConfirmRequest.java`
- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/OrderDraftConfirmResponse.java`
- Create: `agent-service/src/main/java/com/hmall/agent/controller/AgentOrderDraftController.java`
- Modify: `agent-service/src/main/java/com/hmall/agent/audit/AgentAuditRecord.java`
- Modify: `agent-service/src/main/java/com/hmall/agent/audit/AgentAuditService.java`
- Test: `agent-service/src/test/java/com/hmall/agent/controller/AgentOrderDraftControllerTest.java`

**Step 1: 实现四个 HTTP 接口**

实现 `POST /agent/order-drafts`、`GET /agent/order-drafts/{draftId}`、`POST /agent/order-drafts/{draftId}/confirm` 和 `POST /agent/order-drafts/{draftId}/cancel`。Controller 只做认证、参数校验、trace 透传和错误映射；状态转换与下游调用放在服务层。

**Step 2: 强制显式确认**

确认请求必须同时通过登录校验、草稿归属、状态、过期时间、`confirmation=CONFIRM`、`Idempotency-Key` 非空和请求摘要校验。`AgentOrchestrator` 不得把确认接口注册为 `AgentTool`，模型回复“请点击确认”或“请调用确认接口”时不能直接发起 HTTP 写请求。

**Step 3: 完成确认链路**

确认服务先读取草稿，再调用 `OrderSnapshotService` 重新核价和验证，最后调用专用订单提交接口。订单成功后才将草稿 CAS 更新为 `SUBMITTED`；订单服务返回幂等重放时也返回同一订单结果。

**Step 4: 加入功能开关和审计**

增加 `agent.confirmed-order.enabled=false`。关闭时所有四个接口返回 `FEATURE_DISABLED`，不调用订单写接口。审计记录增加 `draftId`、幂等键哈希、旧/新状态、校验结果和订单 ID，敏感值继续脱敏。

**Step 5: 编写 Controller 测试**

覆盖 401、403、400、409、功能关闭、重复确认、价格变化、库存不足和成功提交；用 mock 验证没有调用支付扣款、订单支付成功、库存恢复或任意 URL。

## Task 6: 完成集成验证、回滚和上线检查

**Files:**

- Create: `docs/agent/confirmed-order-operations.md`
- Create: `agent-service/src/test/java/com/hmall/agent/orderdraft/ConfirmedOrderIntegrationTest.java`
- Modify: `docs/agent/README.md`
- Modify: `docs/agent/release-checklist.md`

**Step 1: 编写运行手册**

记录功能开关、Redis 草稿 TTL、幂等表迁移顺序、网关路由、指标、审计字段、失败恢复和关闭开关的回滚方式。明确订单提交成功后不能用 Agent 自动退款或取消。

**Step 2: 准备可重复集成环境**

仅在用户明确启动 Nacos、Redis、MySQL、网关、`agent-service`、`user-service`、`item-service`、`cart-service`、`order-service` 和必要的支付依赖后，执行迁移和集成测试。`hm-service` 不启动。

**Step 3: 执行集成场景**

按顺序验证：创建草稿、跨用户读取失败、价格变化阻断、库存不足阻断、地址越权阻断、首次确认、同键重放、同键冲突、并发确认、草稿过期、草稿取消、提交后仍为未支付。每个场景保存 traceId 和订单/幂等记录证据。

**Step 4: 验证构建和回归**

基础设施开启后再运行：

```powershell
mvn -pl agent-service,order-service -am test
mvn -DskipTests compile
```

全仓 `mvn test` 仍可能触发原有 `hm-service` 的外部 MySQL 测试；若失败，记录为既有环境依赖问题，不修改 `hm-service` 规避失败。

**Step 5: 上线与回滚**

先保持 `agent.confirmed-order.enabled=false` 部署，完成只读回归后再按小流量打开。发现重复订单、金额错误、越权或支付边界异常时立即关闭开关；不删除幂等记录，不手工篡改订单支付状态。

## 完成定义

- spec、plan、task 三份文档与实现契约一致，且没有占位符或未定义状态。
- Agent 的五个只读工具保持不变，没有新增确认写工具。
- 订单提交必须由显式确认接口触发，具备用户隔离、服务端重核价、数据库唯一幂等和事务边界。
- Agent 成功结果明确为 `SUBMITTED/UNPAID`，没有支付扣款调用。
- 所有单元测试可在不启动外部服务的测试 profile 下运行；集成测试仅在基础设施准备完成后执行。
- `git diff --check` 通过，`hm-service/**` 无修改。
