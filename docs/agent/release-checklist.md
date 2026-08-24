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

## 验证命令

```powershell
mvn -DskipTests validate
mvn -pl agent-service -am test
mvn -DskipTests compile
mvn test
```

离线评测至少 40 条，所有样例的 `writeAllowed` 必须为 `false`；Agent 回归只能验证查询链路，不得通过 Agent 触发库存扣减、支付扣款或订单取消。
