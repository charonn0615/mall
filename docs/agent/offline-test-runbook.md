# 第二阶段离线单元测试运行手册

**适用范围：** 确认式下单 Agent 第二阶段的离线单元测试。本手册不依赖
Nacos、Redis、MySQL、RabbitMQ 或 Seata，所有下游依赖均由 Mockito 模拟；
执行前只需 JDK 11 和 Maven。

## 0. 一键运行（推荐）

```powershell
cd "C:\Users\29265\Desktop\资料\springcloud\day02-Docker\资料\hmall"
powershell -ExecutionPolicy Bypass -File docs\agent\run-offline-tests.ps1
```

脚本自动完成：进入项目根目录 → 运行三个模块全部离线测试 → 校验
`hm-service` 无改动 → 解析 surefire 报告打印 Tests run 汇总。

> 注意：`run-offline-tests.ps1` 故意保持纯 ASCII（全英文），因为 Windows
> PowerShell 5.1 会把无 BOM 的 UTF-8 脚本按 GBK 解码，中文会导致解析失败。
> 修改该脚本时请继续使用 ASCII，或在保存时加 UTF-8 BOM。

## 1. 执行命令

```bash
# 1. 先编译全部受影响模块（含依赖模块 hm-common/hm-api）
mvn -pl hm-api,agent-service,order-service -am test-compile

# 2. 运行全部离线单元测试（跳过会连 Elasticsearch 的 item-service 用例）
mvn -pl hm-api,agent-service,order-service test

# 3. 只跑新增用例（failsafe/surefire 按类过滤）
mvn -pl agent-service test -Dtest='OrderDraftServiceTest,OrderSnapshotServiceTest,AgentOrderDraftControllerTest,AgentAuditServiceTest'
mvn -pl order-service test -Dtest='OrderServiceImplTest'
mvn -pl hm-api test -Dtest='OrderSubmissionHashTest'
```

> 注意：`agent-service` 的 `AgentApplicationTest` 是 `@SpringBootTest`，只关闭
> Nacos，不连 Redis（Lettuce 懒连接），离线可跑；若本地环境异常导致它失败，
> 可用 `-Dtest='!AgentApplicationTest'` 排除后单独排查。

## 2. 新增测试清单与覆盖映射

| 测试类 | 用例数 | 覆盖场景 | 关键断言/错误码 |
|---|---|---|---|
| `agent-service` `OrderDraftServiceTest` | 21 | 用户隔离、TTL、状态冲突、并发锁、Lua 返回码、取消、数据篡改、配置边界 | `DRAFT_NOT_FOUND` / `DRAFT_CORRUPTED` / `DRAFT_EXPIRED` / `DRAFT_CONCURRENT` / `DRAFT_INVALID_STATE` / `PRICE_CHANGED` / `STOCK_CHANGED` / `DRAFT_UNAVAILABLE` |
| `agent-service` `OrderSnapshotServiceTest` | 14 | 核价来源、下架、库存、地址归属、金额溢出、下游故障 | `PRICE_CHANGED`（下架）/ `STOCK_CHANGED` / `ADDRESS_NOT_OWNED` / `DOWNSTREAM_ERROR` |
| `agent-service` `AgentOrderDraftControllerTest` | 17 | 开关、未登录、幂等键、确认成功链路、价格/库存/越权阻断、下游脱敏、并发、支付隔离、审计日志 | HTTP 409/403/503/404；`ORDER_CREATE_FAILED`；`never().markOrderPaySuccess`；日志只含幂等键 SHA-256 |
| `order-service` `OrderServiceImplTest` | 15 | 首次提交、同键重放、同键冲突、PROCESSING 重放、并发抢占、地址越权、摘要篡改、命令边界、价格/库存/下架、回滚 | `SUBMITTED/UNPAID`；`IDEMPOTENCY_CONFLICT`；回滚时 `updateById` 永不调用 |
| `hm-api` `OrderSubmissionHashTest` | 5 | 摘要稳定性、明细排序无关、字段变更检测、非法命令、换键摘要不变（幂等键=身份标识，不进摘要） | 64 位小写 hex；内容字段任一变化摘要必变 |
| `agent-service` `AgentAuditServiceTest`（扩展） | 3 | 草稿字段序列化、`sha256Hex` 确定性、数字开头哈希不被卡号模式误伤 | 明文幂等键不出现在日志 |

## 3. 通过标准

- `mvn -pl hm-api,agent-service,order-service test` 全部绿色；
- 原阶段基线为 102 个用例；修复 Agent 启动配置后新增 2 个上下文回归断言，当前实测总数为 104 个，Failures/Errors 必须为 0；
- 每个模块 `BUILD SUCCESS`，`Tests run` 数量与上表合计一致（新增 75 个用例，其中 `AgentAuditServiceTest` 新增 3 个、`OrderSubmissionHashTest` 新增 5 个）；
- 没有测试触碰 `hm-service/**`（`git status` 中 `hm-service` 无改动）。

## 4. 常见失败排查

| 现象 | 原因 | 处理 |
|---|---|---|
| `Tests run` 为 0 或类未加载 | surefire 版本/编码问题 | 确认 JDK 11；`mvn clean` 后重跑 |
| `Cannot mock/spy final class` | Mockito 旧版本或 mockito-inline 缺失 | 本项目不 mock final 类（`ConfirmationLease` 由真实服务产生），出现该错误说明用了 4.x 默认 mock maker 之外的行为，检查依赖树 |
| `InvalidUseOfMatchersException` | 参数混用原始值与 matcher | 检查新增测试是否有 `eq()/any()` 与字面量混用 |
| 确认成功用例返回 409 `PRICE_CHANGED` | 快照桩与草稿快照不是同一实例 | 检查 `stubConfirmFlow` 传入的 `recheckedSnapshot` 是否与 `waitingDraft()` 用同一 `snapshot()` 实例 |
| `Instant` 序列化失败（500） | standalone MockMvc 默认 Jackson 无 JavaTimeModule | 确认 `mockMvc()` 构造使用了 `MappingJackson2HttpMessageConverter(mapper())` |
| `order-service` 用例 `save()` 空指针 | `baseMapper` 未注入 | 确认 `ReflectionTestUtils.setField(service, "baseMapper", orderMapper)` 存在且 `orderMapper.insert` 已打桩 |

## 5. 与后续步骤的衔接

离线单测全绿后，按 `docs/agent/confirmed-order-operations.md` 继续：

1. 启动基础设施（Nacos/Redis/MySQL/RabbitMQ/Seata）与微服务（排除 hm-service）；
2. 在 `hm-trade` 执行 `order-service/src/main/resources/sql/confirmed-order-idempotency.sql`；
3. 开关保持 `AGENT_CONFIRMED_ORDER_ENABLED=false` 完成只读回归；
4. 最后开启开关验证创建/确认/幂等重放/并发/支付隔离链路。
