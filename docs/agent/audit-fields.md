# Agent 审计字段

Task 6 的审计采用结构化日志，不新增 Agent 业务表，也不把订单、支付或库存数据复制到 Agent 服务。

每次模型调用和工具调用输出一条 `agent_audit` JSON 日志。推荐日志平台按 `traceId` 聚合一次请求，并按 `toolName`、`success`、`errorCode` 和 `durationMs` 统计稳定性。

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `traceId` | string | 请求链路标识；由网关透传或 Agent 生成。 |
| `userId` | number | 网关登录上下文中的用户 ID，不接受模型或请求体伪造。 |
| `conversationId` | string | 会话标识；Redis Key 同时包含 `userId`。 |
| `modelName` | string | 模型配置名；模型 API Key 永不写入。工具调用时可以为空。 |
| `toolName` | string | 五个只读工具之一；模型调用时可以为空。 |
| `durationMs` | number | 本次模型或工具调用耗时，单位毫秒。 |
| `success` | boolean | 调用是否得到成功结果。 |
| `errorCode` | string | 受控错误码，例如 `MODEL_UNAVAILABLE`、`TOOL_TIMEOUT` 或 `DOWNSTREAM_ERROR`。 |
| `parameterSummary` | string | 参数短摘要；密码、Token、Authorization、API Key、银行卡号等会替换为 `[REDACTED]`。不记录完整用户原话。 |
| `promptTokens` | number | 模型返回的输入 Token 数；模型未返回时为 `null`。 |
| `completionTokens` | number | 模型返回的输出 Token 数；模型未返回时为 `null`。 |
| `totalTokens` | number | 模型返回的总 Token 数；模型未返回时为 `null`。 |

## 脱敏约束

- 字段名匹配 `password`、`token`、`authorization`、`apiKey`、`secret`、银行卡相关名称时，值整体写为 `[REDACTED]`。
- 独立出现的 13 至 19 位连续数字按银行卡号处理，即使它没有敏感字段名也会被替换。
- 换行会先转换为空格，避免用户输入伪造额外日志行。
- 审计序列化失败不会打印原始记录，只输出固定的 `AUDIT_SERIALIZATION_ERROR`。
- 审计日志只用于观测，不作为订单、支付、库存等业务状态的事实来源。
