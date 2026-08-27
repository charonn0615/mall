# 商城 Agent MVP

本目录记录微服务版本商城 Agent 的只读 MVP 契约和运行约束。Agent 独立部署为
`agent-service`，默认端口为 `8087`，通过 `hm-api` 的 Feign 契约访问现有微服务。

## 启动范围

完整联调启动范围只包含以下组件：

- 基础设施：Nacos、MySQL、Redis、RabbitMQ、Seata
- 业务微服务：`item-service`、`cart-service`、`order-service`、`pay-service`、`user-service`
- 接入层：`hm-gateway`
- Agent：`agent-service`

`hm-service` 是历史单体模块，仅作参考，不参与本 Agent 的启动、依赖或改造。Agent 不直接访问数据库，也不修改商品、库存、订单、支付或用户服务的业务逻辑。

## 本轮边界

第一版 Agent 对话仍只允许以下五个只读工具：`searchItems`、`getItemDetail`、`queryMyCart`、`queryMyOrder`、`queryPayStatus`。不支持通过模型工具自动下单、支付扣款、退款、取消订单、售后、RAG、多 Agent 或流式响应。

第二阶段已增加独立的确认式订单草稿 HTTP 代码，但功能开关默认关闭：
`agent.confirmed-order.enabled=false`。它不会成为模型工具；只有用户调用
`/agent/order-drafts` 创建草稿并在独立请求中提交 `confirmation=CONFIRM`、
`Idempotency-Key` 后，才可能进入 `order-service` 的幂等订单提交接口。提交成功
只表示 `SUBMITTED/UNPAID`，不代表支付成功。完整边界见
[confirmed-order-operations.md](confirmed-order-operations.md) 和
[确认式下单规格](../superpowers/specs/2026-08-24-confirmed-order-agent.md)。

用户身份只能来自网关校验 JWT 后透传的 `user-info`。请求体中的 `userId`、模型返回的 `userId` 以及工具参数中的伪造身份均不可信。

## 构建与配置

```powershell
# 验证根工程及模块关系
mvn -DskipTests validate

# 仅编译 Agent 及其 Maven 依赖（不会把 hm-service 作为 Agent 依赖）
mvn -pl agent-service -am -DskipTests compile
```

运行时需要通过环境变量或 Nacos 注入模型配置，不把 API Key 写入仓库：

```powershell
$env:AGENT_MODEL_BASE_URL = "https://模型服务.example/v1"
$env:AGENT_MODEL_API_KEY = "<secret>"
$env:AGENT_MODEL_NAME = "<model-name>"
```

Nacos 地址默认沿用 `192.168.100.128:8848`；Agent 默认端口为 `8087`，Redis 默认连接本机 `6379`，详细配置见 `agent-service/src/main/resources/application.yaml`。

## 网关路由示例

将下面的 JSON 配置到 Nacos 的 `gateway-routes.json`。`/agent/**` 不得加入网关匿名白名单，且必须先完成 JWT 校验再透传 `user-info`。

```json
[
  {
    "id": "agent-service",
    "uri": "lb://agent-service",
    "predicates": [{"name": "Path", "args": {"_genkey_0": "/agent/**"}}],
    "filters": []
  }
]
```

## HTTP 入口

MVP 入口为同步接口 `POST /agent/chat`：

```json
{"conversationId":"c1001","message":"100元以内的蓝牙耳机"}
```

工具 JSON Schema、身份要求、超时和错误码见 [tool-contract.md](tool-contract.md)。固定离线评测样例见 [evaluation-set.jsonl](evaluation-set.jsonl)。

确认式订单草稿接口：

```text
POST /agent/order-drafts
GET  /agent/order-drafts/{draftId}
POST /agent/order-drafts/{draftId}/confirm
POST /agent/order-drafts/{draftId}/cancel
```

功能开关关闭时，上述接口返回 `FEATURE_DISABLED`，不会访问订单写接口。

### 第三阶段集成验证（2026-08-27）

已在真实基础设施上完成六个业务服务、网关和 Nacos 注册核验，`hm-service` 未启动。
开关关闭时四个草稿接口均返回 HTTP 503；临时开启后完成确认下单、同键重放、异键冲突、
并发确认、取消、地址越权和过期草稿验证。成功结果为 `SUBMITTED/UNPAID`，当前没有外部真实
支付渠道，Agent 确认路径不调用 PayClient。离线回归最终为 `108/108`；具体响应、SQL、日志和
回滚边界见 [confirmed-order-operations.md](confirmed-order-operations.md) 与第三阶段 SDD 文档。

## 运行检查

Redis 会话、审计字段、限流、429 响应和故障处理见 [operations.md](operations.md)，审计字段脱敏规则见 [audit-fields.md](audit-fields.md)。发布前按 [release-checklist.md](release-checklist.md) 检查网关鉴权、工具白名单、Redis TTL 和日志脱敏。
