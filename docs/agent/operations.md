# Agent 运维与安全

## 路由和鉴权

Agent 路由由 Nacos 的 `gateway-routes.json` 动态加载，示例：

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

`/agent/**` 不得加入 `hm.jwt` 的匿名 `excludePaths`。网关先校验 `Authorization: Bearer <JWT>`，再覆盖下游请求中的 `user-info`；Agent 不把请求体、模型参数或客户端自带的 `userId` 当成身份来源。

## 限流

Agent 服务自身对 `/agent/**` 提供最后一道单实例保护：

- 按用户 ID 和客户端 IP 分别统计每分钟请求数，任一分桶超过 `AGENT_RATE_LIMIT_PER_MINUTE` 就返回 `429`。
- 同一用户的并发会话默认最多 4 个，由 `AGENT_MAX_CONCURRENT_SESSIONS` 配置。
- 429 响应带 `Retry-After: 60`，错误体只包含稳定的 `errorCode` 和中文提示，不包含堆栈或内部地址。
- 进程内计数器只适合 MVP 单实例兜底；多实例部署必须在网关或共享 Redis 使用全局限流，否则每个实例都会拥有独立额度。
- 工具轮数仍由 `agent.max-tool-rounds` 控制，默认 6；这与 HTTP 请求限流是两层不同的保护。

主要环境变量：

```text
AGENT_RATE_LIMIT_PER_MINUTE=60
AGENT_MAX_CONCURRENT_SESSIONS=4
AGENT_TOOL_TIMEOUT_MS=2000
AGENT_MAX_TOOL_ROUNDS=6
```

## Redis 会话

会话 Key 格式为 `agent:conversation:{userId}:{conversationId}`，保存最近 20 条带 `role`、`content` 和 `timestamp` 的消息，最后一次成功保存后 24 小时过期。Redis 不可用、数据损坏或消息过长时，Agent 返回受控提示；不会把 Redis 地址、Key 或异常堆栈返回给用户。

## 日志和指标

- 模型调用和工具调用输出 `agent_audit` 结构化日志，字段定义见 [audit-fields.md](audit-fields.md)。
- 使用 `traceId` 关联网关、Agent、模型和 Feign 日志；模型 API Key、JWT、密码、Token、Authorization 和银行卡号不得进入日志。
- Actuator 暴露 `health`、`info`、`metrics`，部署时应由内部监控网络访问，不对公网开放管理端点。
- 建议监控模型延迟/错误率、工具耗时/失败率、Redis 可用性、429 数量和 Token 消耗；MVP 不把这些指标写入业务数据库。

## 故障处理

| 故障 | 用户侧行为 | 运维检查 |
| --- | --- | --- |
| 模型未配置或不可用 | 返回模型暂时不可用 | 检查 `AGENT_MODEL_BASE_URL`、模型名和供应商连通性，不打印 API Key。 |
| Redis 不可用 | 返回会话存储暂时不可用 | 检查 Redis 连接、TTL 和容量；恢复后重试，不切换到跨用户内存共享。 |
| 下游查询超时/500 | 工具结果为 `TOOL_TIMEOUT` 或 `DOWNSTREAM_ERROR` | 查看 traceId 对应微服务日志，Agent 不执行重试写操作。 |
| 请求过频/并发过高 | 返回 429 和 `Retry-After` | 调整网关/共享 Redis 限流，谨慎提高单实例环境变量。 |

本轮不处理订单创建、支付扣款、库存修改、退款、取消订单、RAG 或多 Agent；任何此类请求都只能得到拒绝或解释性回答。
