# 确认式下单 Agent 第二阶段规格说明

**状态：** Proposed（仅完成规格设计，尚未实现）  
**适用项目：** 微服务版本 `hmall`   
**前置计划：** `docs/superpowers/plans/2026-08-17-mall-agent-upgrade.md` 的 Task 1–8  
**排除范围：** `hm-service` 单体模块始终只作参考，不参与本阶段改造。

## 1. 目标

在当前只读 Agent MVP 的基础上，增加“订单草稿—用户明确确认—幂等提交订单”的受控链路。Agent 可以帮助用户整理购物车、展示核价结果和生成待确认草稿，但不能根据模型输出自动提交订单，也不能直接扣款、退款、改库存或改变支付状态。

本阶段的核心安全边界是：

1. 模型只能提出“建议创建草稿”或“请求用户确认”的文本，不拥有确认权限。
2. 草稿中的用户、商品、数量、价格、总金额和收货地址都必须由服务端从登录上下文或下游服务重新取得。
3. 只有已登录用户在独立确认接口中提交固定确认语义，并携带 `Idempotency-Key`，才允许进入订单提交流程。
4. 订单写入由 `order-service` 的事务负责；Agent 不直接访问数据库，不复用“标记订单已支付”接口，不调用支付扣款接口。

## 2. 非目标与禁止事项

本阶段不包含以下内容：

- 支付扣款、退款、支付回调伪造或订单支付状态修改。
- Agent 直接调用 `PUT /orders/{orderId}` 之类的支付状态写接口。
- Agent 直接修改库存、购物车或用户余额。
- 自动确认、自动下单、后台自主下单或定时下单。
- RAG、向量数据库、多 Agent、SSE/WebSocket 和前端页面。
- 对 `hm-service`、现有单体业务代码或其数据库做任何修改。
- 在草稿阶段把价格、库存、地址文本或用户 ID 当作客户端可信输入。

## 3. 参与者与责任

| 参与者 | 责任 | 不得承担的责任 |
|---|---|---|
| `agent-service` | 解析意图、读取购物车/商品/地址、保存草稿、展示核价、接收显式确认、传递幂等请求 | 直接访问数据库、直接扣款、直接改库存、替用户确认 |
| `order-service` | 校验订单命令、事务创建订单明细、写入幂等记录、协调库存扣减和购物车清理 | 信任 Agent 传入的总金额、用户 ID 或已支付状态 |
| `item-service` | 返回当前商品价格、上下架状态和可售库存 | 接收 Agent 的任意库存修改请求 |
| `cart-service` | 返回当前用户购物车快照 | 因模型文本而执行清空或修改购物车 |
| `user-service` | 按当前用户校验地址归属并返回地址快照 | 返回其他用户地址 |
| 支付服务 | 后续由用户或独立支付流程发起支付 | 本阶段被 Agent 直接调用扣款 |

## 4. 草稿状态机

```text
创建并保存快照
      |
      v
    DRAFT ----校验完成----> WAITING_CONFIRM
      |                         |
      | TTL 到期                 | 用户明确确认 + 幂等校验 + 再核价
      v                         v
   EXPIRED                  SUBMITTED
      ^                         |
      |                         | 后续支付由独立流程处理
      +----用户取消 <------ CANCELLED
```

状态转换必须由服务端执行，允许的转换如下：

| 当前状态 | 触发条件 | 下一状态 | 是否产生订单写入 |
|---|---|---|---|
| `DRAFT` | 草稿快照和地址校验完成 | `WAITING_CONFIRM` | 否，仅写 Redis 草稿 |
| `WAITING_CONFIRM` | 用户调用确认接口且校验通过 | `SUBMITTED` | 是，由 `order-service` 负责 |
| `WAITING_CONFIRM` | 用户调用取消接口 | `CANCELLED` | 否 |
| `WAITING_CONFIRM` | Redis TTL 到期或服务端发现过期 | `EXPIRED` | 否 |
| `SUBMITTED`、`CANCELLED`、`EXPIRED` | 任意重复请求 | 原状态 | 否，不允许状态回退 |

`SUBMITTED` 只表示订单已提交，不表示已支付。Agent 不得生成或写入 `PAYMENT_SUCCESS`。

## 5. HTTP 契约

所有接口都要求网关 JWT 鉴权，服务端从 `UserContext.getUser()` 取得用户 ID。请求体中的 `userId` 字段不被接受；如果出现该字段，应忽略并记录安全审计，或由参数校验直接拒绝。

### 5.1 创建订单草稿

`POST /agent/order-drafts`

请求示例：

```json
{
  "conversationId": "c1001",
  "source": "CART",
  "itemIds": [1001, 1002],
  "addressId": 3001,
  "paymentType": 1
}
```

规则：

- `source=CART` 时读取当前登录用户的购物车；`itemIds` 为空表示使用全部购物车条目，非空表示只选指定条目。
- `itemIds`、数量、价格和库存来自下游查询结果，不从请求体接收数量或金额。
- `addressId` 必须由 `user-service` 按当前用户校验归属；地址文本只保存为展示快照。
- `paymentType` 只允许项目定义的整数枚举，第一阶段仅校验并传递，不触发支付。
- 创建成功后返回 `WAITING_CONFIRM` 草稿；模型仍必须等待用户显式确认。

响应示例：

```json
{
  "draftId": "d_7f3b8b7e",
  "conversationId": "c1001",
  "status": "WAITING_CONFIRM",
  "expiresAt": "2026-08-24T15:30:00+08:00",
  "items": [
    {"itemId": 1001, "num": 2, "unitPrice": 9900, "title": "蓝牙耳机"}
  ],
  "address": {"addressId": 3001, "contact": "张三", "mobile": "138****0000"},
  "totalFee": 19800,
  "paymentStatus": "UNPAID",
  "traceId": "t-1001"
}
```

金额单位沿用现有订单服务的整数分格式。响应中的金额是服务端快照，不能被客户端回传覆盖。

### 5.2 查询订单草稿

`GET /agent/order-drafts/{draftId}`

只能读取当前用户自己的 Redis 草稿。`draftId` 不存在、用户不匹配和已过期分别返回受控错误，不返回 Redis key、用户 ID 或内部异常堆栈。

### 5.3 明确确认并提交

`POST /agent/order-drafts/{draftId}/confirm`

请求头：

```text
Authorization: Bearer <user-jwt>
Idempotency-Key: 01J6-CONFIRM-C1001-0001
X-Trace-Id: t-1002
```

请求体：

```json
{
  "confirmation": "CONFIRM"
}
```

规则：

- `confirmation` 必须精确等于 `CONFIRM`；“好的”“就这样”“帮我买”等自然语言不能直接作为确认凭证。
- 确认接口不接受 `totalFee`、`unitPrice`、`userId`、`stock`、`orderStatus` 或 `paymentStatus`。
- 服务端必须原子检查草稿状态、用户归属、过期时间和幂等键，然后重新查询价格、上下架、库存和地址归属。
- 任一商品价格、可售状态、库存数量或地址归属变化，都返回校验错误并保持草稿为 `WAITING_CONFIRM`，不创建订单。
- 首次成功返回订单 ID 和 `SUBMITTED`；同一幂等键重复请求返回完全相同的成功结果；同一幂等键对应不同草稿或不同请求摘要时返回冲突。
- `order-service` 负责最终事务、唯一约束和业务写入。Agent 不调用支付扣款。

成功响应示例：

```json
{
  "draftId": "d_7f3b8b7e",
  "status": "SUBMITTED",
  "orderId": 90001,
  "paymentStatus": "UNPAID",
  "traceId": "t-1002"
}
```

### 5.4 取消草稿

`POST /agent/order-drafts/{draftId}/cancel`

该接口只允许取消 `DRAFT` 或 `WAITING_CONFIRM` 草稿。它不取消已提交订单，不调用支付、库存恢复或订单取消业务接口。

## 6. 数据与幂等设计

### 6.1 Redis 草稿

Key 格式固定为：

```text
agent:order-draft:{userId}:{draftId}
```

值至少包含：`draftId`、`userId`、`conversationId`、`status`、`source`、商品明细快照、地址快照、服务端计算的 `totalFee`、`paymentType`、`createdAt`、`expiresAt`、`version` 和 `snapshotHash`。第一版草稿 TTL 为 30 分钟，具体值由 `AgentProperties` 配置且不得超过 2 小时。

### 6.2 订单幂等记录

订单服务需要新增独立幂等记录，至少保存：`user_id`、`draft_id`、`idempotency_key`、`request_hash`、`order_id`、`result_status`、`created_at`、`updated_at`。数据库唯一约束为 `(user_id, idempotency_key)`；不得只依赖 Redis 锁。

订单提交必须使用数据库事务：先登记或锁定幂等记录，再校验和写订单、明细及库存相关事务；重复请求读取已完成结果。幂等记录处于处理中且超时的恢复策略必须由订单服务定义，Agent 不自行“猜测成功”。

## 7. 安全、不变量与错误码

服务端必须持续满足以下不变量：

- `userId` 永远来自登录上下文，草稿 key、订单幂等记录和下游调用使用同一个用户。
- 服务端计算总金额，客户端和模型不能覆盖金额、数量、库存或支付状态。
- 地址查询必须走当前用户归属校验；不能只按地址 ID 查询后信任结果。
- 确认是独立 HTTP 动作，不是模型工具调用；模型工具白名单不得加入 `confirmOrderDraft`。
- 所有写操作均有审计事件，记录脱敏后的用户、草稿、幂等键摘要、状态转换和结果。

统一错误码：

| 错误码 | HTTP | 说明 |
|---|---:|---|
| `DRAFT_NOT_FOUND` | 404 | 草稿不存在 |
| `DRAFT_FORBIDDEN` | 403 | 草稿不属于当前用户 |
| `DRAFT_INVALID` | 400 | 草稿标识、来源、支付类型或快照字段无效 |
| `DRAFT_CORRUPTED` | 500 | Redis 草稿元数据与 JSON 快照不一致 |
| `DRAFT_UNAVAILABLE` | 503 | 草稿 Redis 存储暂时不可用 |
| `FEATURE_DISABLED` | 503 | 确认式下单功能开关关闭 |
| `DRAFT_EXPIRED` | 409 | 草稿已过期 |
| `DRAFT_INVALID_STATE` | 409 | 当前状态不允许该动作 |
| `DRAFT_CONCURRENT` | 409 | 草稿正在被其他请求处理或版本已变化 |
| `CONFIRMATION_REQUIRED` | 400 | 缺少精确确认语义 |
| `PRICE_CHANGED` | 409 | 重新核价发现变化 |
| `STOCK_CHANGED` | 409 | 重新校验库存失败 |
| `ADDRESS_NOT_OWNED` | 403 | 地址不属于当前用户 |
| `IDEMPOTENCY_REPLAY` | 200 | 相同请求重复确认，返回原结果 |
| `IDEMPOTENCY_CONFLICT` | 409 | 幂等键被不同请求复用 |
| `ORDER_CREATE_FAILED` | 502 | 订单服务未完成提交 |
| `DOWNSTREAM_ERROR` | 502 | 创建草稿时只读下游服务调用失败 |
| `PAYMENT_NOT_STARTED` | 409 | 本阶段不执行支付 |

## 8. 可观测性与上线控制

审计日志至少包含 `traceId`、`userId`、`draftId`、`idempotencyKeyHash`、旧状态、新状态、核价结果、下游耗时、订单 ID 和错误码。API Key、JWT、支付密码、完整手机号和完整地址不得进入日志。

新增功能必须受 `agent.confirmed-order.enabled` 功能开关控制，默认 `false`。关闭时，现有 `/agent/chat` 和五个只读工具保持原行为，订单草稿接口返回 `FEATURE_DISABLED`，不访问订单写接口。回滚优先关闭开关；已提交订单由订单服务正常处理，不能通过 Agent 回滚或退款。

## 9. 验收标准

1. 未登录用户无法创建、读取、确认或取消草稿。
2. 用户 A 无法读取或确认用户 B 的草稿。
3. 模型只生成建议文本时不会产生订单；没有独立 `CONFIRM` 请求就不会调用订单提交接口。
4. 价格、库存、上下架或地址归属变化时不会创建订单。
5. 同一用户、同一幂等键重复确认只产生一个订单，并返回一致结果。
6. 不同草稿复用同一幂等键会失败，不会产生第二个订单。
7. 确认成功后的状态是 `SUBMITTED/UNPAID`，Agent 不触发扣款或支付成功写入。
8. 草稿过期、取消和失败均可审计，且状态不可回退。
9. 单元测试不依赖运行中的 MySQL、Redis、Nacos 或任意大模型；集成测试只有在用户明确启动基础设施后执行。
10. 本阶段修改列表不包含 `hm-service/**`。
