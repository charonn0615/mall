# 确认式下单 Agent 第三阶段：基础设施集成任务清单

**状态：** In progress（G0–G5 已通过；G6 收尾待完成）
**前置：** 第二阶段离线测试原基线全绿（102/102）；前一轮启动配置修复后为 104/104，本轮补齐 Agent Feign、地址归属和过期语义并增加安全日志回归断言，当前回归为 108/108；G0 文档评审通过。
**执行边界：** 不启动/修改 `hm-service`；本轮按缺陷证据修复 Agent Feign 传播与日志安全、订单幂等写入兼容性、确认重放一致性、过期语义和地址异常映射，不接入外部支付渠道、不手工改写订单支付状态；每个 Gate 的证据由执行者提供、reviewer 核对通过后进入下一步。

## G0：文档评审

- [x] 评审 spec 目标/非目标/拓扑/迁移契约/场景表/验收标准（`docs/superpowers/specs/2026-08-26-confirmed-order-integration.md` 第 1–8 节）
- [x] 评审 plan 阶段划分与 Gate 定义，确认无跳步路径
- [x] 评审本 task 清单与 spec/plan 的映射一致性
- [x] 确认回滚路径：任何异常第一动作 = 停止 + 关闭开关 + 留证据
- [x] Reviewer 书面确认 G0 通过（评审记录见 spec 第 9.1 节）

## G1：基础设施

- [x] MySQL 探测：`mysql -h192.168.100.128 -uroot -p1234 -e "SHOW DATABASES;"` 含 hm-user/hm-item/hm-cart/hm-trade/hm-pay
- [x] Nacos 探测：`curl http://192.168.100.128:8848/nacos/v1/console/health/readiness` 返回 200/OK
- [x] Redis 探测：Redis PING 返回 `+PONG`
- [x] RabbitMQ 探测：使用已授权管理凭据请求 `http://192.168.100.128:15672/api/overview` 返回 200（凭据不写入仓库）
- [x] Seata 探测：虚拟机内 `netstat -anp | grep 8099` 有监听（或本机 telnet 通）
- [x] Nacos 共享配置存在性只读确认（shared-jdbc/shared-seata/shared-amqp/shared-log/shared-swagger）
- [x] Reviewer 核对证据，G1 通过（五端口、五个业务库、Redis、Nacos、Seata、RabbitMQ 管理 API 均已完成只读核验）

**G1 证据记录（2026-08-26，宿主机视角）：**

- `8848/3306/6379/5672/8099` 均为 `TcpTestSucceeded=True`；RabbitMQ 管理端口 `15672` 也可达。
- MySQL `SHOW DATABASES` 已确认 `hm-user`、`hm-item`、`hm-cart`、`hm-trade`、`hm-pay` 存在。
- Nacos readiness 为 HTTP 200；`shared-jdbc.yaml`、`shared-seata.yaml`、`shared-amqp.yaml`、`shared-log.yaml`、`shared-swagger.yaml` 均为 HTTP 200 且返回非空内容。
- Redis 原始 PING 返回 `+PONG`；RabbitMQ `/api/overview` 使用已授权管理凭据返回 HTTP 200，凭据未写入仓库或证据文档。

## G2：幂等表迁移

- [x] 备份：`mysqldump -h192.168.100.128 -uroot -p1234 hm-trade > hm-trade-bak-YYYYMMDD.sql`，备份文件存在（`hm-trade-bak-20260826-163632.sql`）
- [x] 静态审查 `confirmed-order-idempotency.sql`：仅 CREATE TABLE IF NOT EXISTS，无 UPDATE/DELETE/DROP/ALTER
- [x] 执行迁移：`mysql -h192.168.100.128 -uroot -p1234 hm-trade < order-service/src/main/resources/sql/confirmed-order-idempotency.sql`，返回码 0
- [x] `SHOW CREATE TABLE hm-trade.order_idempotency;` 输出留档，结构与 spec 4.1 逐项一致
- [x] `SHOW INDEX FROM hm-trade.order_idempotency;` 确认 uk 与 idx 两条索引
- [x] Reviewer 核对证据，G2 通过

**G2 证据记录（2026-08-26）：**

- 备份文件：`hm-trade-bak-20260826-163632.sql`，大小 20,168 bytes，`mysqldump` 返回码 0。
- 迁移脚本静态扫描未发现 `UPDATE`、`DELETE`、`DROP` 或 `ALTER`；包含 `CREATE TABLE IF NOT EXISTS`、唯一索引和草稿普通索引。
- 迁移返回码为 0；表元数据为 `InnoDB`、`utf8mb4`。
- `SHOW INDEX` 已确认 `uk_order_idempotency_user_key(user_id, idempotency_key)` 和 `idx_order_idempotency_draft(user_id, draft_id)`。

## G3：服务启动

**当前进度（2026-08-27）：** 六个业务服务与 `hm-gateway` 均已完成端口监听/Nacos 注册；老服务用 `/v2/api-docs` 做存活探针，agent-service 用 `/actuator/health`，网关用有效的 Agent 鉴权探针。前置阶段为解决 Nacos 客户端 UTF-8/共享配置兼容问题，已按用户明确授权一次性重新发布 `shared-seata.yaml`、`shared-swagger.yaml`、`shared-amqp.yaml`，后续不再写入共享配置。

- [x] user-service(8086) 启动，`/v2/api-docs` 返回 200，Nacos 已注册
- [x] item-service(8081) 启动，`/v2/api-docs` 返回 200，Nacos 已注册
- [x] cart-service(8082) 启动，`/v2/api-docs` 返回 200，Nacos 已注册
- [x] order-service(8084) 启动，`/v2/api-docs` 返回 200，Nacos 已注册，Mapper XML 加载无启动异常
- [x] pay-service(8085) 启动，`/v2/api-docs` 返回 200，Nacos 已注册；仅验证启动/注册/存活，未执行支付
- [x] agent-service(8087) 启动，`/actuator/health` 返回 200 `UP`，Nacos 已注册
- [x] hm-gateway(8080) 启动，`GET /agent/order-drafts/probe-no-jwt`（无 JWT）返回 401
- [x] 确认 `hm-service` 未启动（8080 由网关占用）
- [x] Reviewer 核对六个业务服务与网关证据，G3 通过

**G3 复核结果（2026-08-27）：**

- 六个业务服务的存活探针均返回 200；agent-service `/actuator/health` 返回 `{"status":"UP"}`。Nacos 实例列表确认 user/item/cart/order/pay/agent/gateway 均为健康实例，各一实例。
- pay-service 启动日志包含 `Tomcat started on port(s): 8085`、`nacos registry ... pay-service ... register finished` 和 `Started PayApplication`；本阶段未调用支付接口。
- Nacos `gateway-routes.json` 只读结果确认存在 `/agent/** -> lb://agent-service`。旧探针 `/hi` 无对应路由，返回 404；已改用有效 Agent 路由，无 JWT 的 `GET /agent/order-drafts/probe-no-jwt` 返回 401。
- 8080 由网关监听，`hm-service` 未启动。JDK 17 兼容性所需的 `--add-opens` 仅作为运行参数处理；本轮源码变更均在 Agent、hm-api Feign 日志配置和 order-service 幂等 Mapper，未接入外部支付。
- **Reviewer 结论：G3 通过。**

## G4：开关关闭回归

- [x] 确认 agent-service 开关为 false（恢复后复核）
- [x] S1：POST /agent/order-drafts → 503 FEATURE_DISABLED
- [x] S1：GET /agent/order-drafts/{id} → 503 FEATURE_DISABLED
- [x] S1：POST /agent/order-drafts/{id}/confirm → 503 FEATURE_DISABLED
- [x] S1：POST /agent/order-drafts/{id}/cancel → 503 FEATURE_DISABLED
- [x] order-service 日志确认无 submitConfirmedOrder 调用，探针期间日志大小无变化
- [x] 离线测试回归：`powershell -ExecutionPolicy Bypass -File docs\agent\run-offline-tests.ps1` → 108/108，Failures/Errors=0（新增地址归属、过期语义与 Feign 安全日志回归断言）
- [x] Reviewer 核对证据，G4 通过

**G4 历史取证结果（2026-08-27，修复前）：**

- JVM 启动参数保留 `AGENT_CONFIRMED_ORDER_ENABLED=false`，开关未开启。
- 直接请求 create/get/confirm/cancel 四个草稿接口时均命中 `FEATURE_DISABLED` 业务异常，但实际 HTTP 响应为 500，不符合计划要求的 503；Agent 日志显示异常未被 `CommonExceptionAdvice` 处理。
- `/actuator/health` 同时为 503，Redis health 日志显示连接 `localhost:6379`，说明当前配置键没有把远程 Redis 地址绑定到客户端。
- 订单服务未出现 `submitConfirmedOrder` 调用证据；未执行订单写入、支付扣款、库存修改。修复后离线脚本已重跑，hm-api `9/9`、order-service `15/15`、agent-service `80/80`，汇总 `104/104` 且 Failures/Errors=0。
- **Reviewer 结论：修复前 G4 不通过。** 该段保留为历史证据；修复后最终 G4 已按下述结果通过。

**G4 最终取证结果（2026-08-27）：**

- Agent 已恢复 `AGENT_CONFIRMED_ORDER_ENABLED=false`；四个接口均返回 HTTP 503，响应码为 `FEATURE_DISABLED`，未触发订单写入。
- 离线脚本最终重跑汇总 `108/108`：hm-api `10/10`、order-service `15/15`、agent-service `83/83`，Failures/Errors 均为 `0`。脚本通过临时 ASCII `X:` SUBST 路径规避 Windows 中文工作区路径导致的 Maven/Javac 全量重建类路径异常，执行后已解除映射。
- **Reviewer 结论：G4 通过。**

## G5：开关开启全链路验证

**本轮执行边界：** 用户已明确允许确认下单；支付没有外接真实渠道。仍不启动/修改 `hm-service`，支付只验证 Agent 隔离与订单保持未支付。

- [x] 临时以 `AGENT_CONFIRMED_ORDER_ENABLED=true` 启动 agent-service，完成后恢复 `false`
- [x] 登录、商品查询、加购与购物车查询成功（均通过网关）
- [x] 草稿创建成功进入 `WAITING_CONFIRM`，查询成功，随后安全取消为 `CANCELLED`
- [x] 负向确认探针：不存在草稿返回 404；缺少 Idempotency-Key 返回 409
- [x] 首次确认：返回 `200 SUBMITTED/UNPAID`，幂等表 `SUCCEEDED` 一行，库存扣减一次、购物车清空
- [x] 同键重放：返回相同 `orderId`，库存不重复扣减，幂等表仍一行
- [x] 同键不同内容：返回 `409 IDEMPOTENCY_CONFLICT`
- [x] 并发确认：一次 `200`、一次 `409 DRAFT_CONCURRENT`，幂等表一行、库存只扣一次
- [x] 取消草稿：返回 `200 CANCELLED`，不创建订单
- [x] 支付隔离：Agent 确认路径无 PayClient 实际调用，订单保持 `UNPAID`；pay-service 无外接真实渠道（order-service 既有未支付订单检查逻辑可能查询内部 pay-service）
- [x] 审计与日志修复：`AGENT_AUDIT` 含所需字段且只记录哈希，Feign 默认日志级别改为 `NONE`
- [x] G5 完整通过：S8 返回 `403 ADDRESS_NOT_OWNED`；S14 自然 TTL 后返回 `409 DRAFT_EXPIRED`

**G5 取证结果（2026-08-27）：**

- 登录返回 200（用户 Jack），商品查询、加购、购物车查询与地址查询均成功。
- 历史失败：Agent Feign 未传播 `user-info`，购物车快照为空并返回 400 `购物车中没有可下单商品`。随后补齐 `DefaultFeignConfig` 默认配置并增加 `AgentApplicationFeignConfigTest`；修复后同一登录用户草稿成功进入 `WAITING_CONFIRM`，查询成功，随后安全取消为 `CANCELLED`。
- 不存在草稿的确认返回 404 `DRAFT_NOT_FOUND`；缺少幂等键返回 409。S6 改价和 S7 库存变化均阻断确认。
- 成功订单示例：`2092861640040607746`、`2092866499494113281`、`2092867060557770753`、`2092872274274775042`，均为 `UNPAID`；测试数据按约束保留，未手工删除或改写支付状态。
- S10/S11/S12/S13 均按预期通过。S8 使用 Rose 用户地址 64 验证，Jack 创建草稿返回 `403 ADDRESS_NOT_OWNED`，未写入草稿或订单；S14 使用合法最短 TTL 自然过期后返回 `409 DRAFT_EXPIRED`，未写入订单。
- 原先 Feign `FULL` 日志会泄露明文幂等键，已改为 `Logger.Level.NONE` 并新增回归断言；修复后临时确认日志含审计哈希、无明文键和 Agent PayClient 实际调用。历史日志中的旧明文证据保留，不作删除处理。
- **Reviewer 结论：G5 S2–S16 全部通过。**

- [x] 以 `AGENT_CONFIRMED_ORDER_ENABLED=true` 重启 agent-service，确认开关生效
- [x] S2：登录拿 JWT；加购商品
- [x] S3：创建草稿 → 201 WAITING_CONFIRM，金额与商品价格一致（留 traceId）
- [x] S4：查询草稿 → 200，mobile 脱敏
- [x] S5：另一用户读取同 draftId → 404
- [x] S6：改价/下架后确认 → 409 PRICE_CHANGED，无订单
- [x] S7：减库存后确认 → 409 STOCK_CHANGED，无订单
- [x] S8：他人地址建草稿 → 403 ADDRESS_NOT_OWNED
- [x] S9：首次确认 → 200 SUBMITTED/UNPAID + orderId；幂等表一行 SUCCEEDED；库存扣一次
- [x] S10：同键重放 → 200 同一 orderId；库存不再次扣减；幂等表仍一行
- [x] S11：同键不同内容 → 409 IDEMPOTENCY_CONFLICT
- [x] S12：并发确认 → 至多一个 200，另一个 409；幂等表一行（并行命令见下）
- [x] S13：取消草稿 → 200 CANCELLED，无订单
- [x] S14：过期草稿 → 409 DRAFT_EXPIRED
- [x] S15：Agent 确认路径无 PayClient 调用，订单仍未支付；内部既有未支付订单检查逻辑与 Agent 提交流程隔离
- [x] S16：agent-service AGENT_AUDIT 日志含 draftId/statusTransition/repricingResult/idempotencyKeyHash/orderId，无明文键与令牌
- [x] Reviewer 逐场景核对证据，G5 通过

并发确认参考命令（PowerShell 5.1，两个后台任务同时打同草稿）：

```powershell
$h = @{ Authorization = "Bearer <JWT>"; "Idempotency-Key" = "key-1"; "Content-Type" = "application/json" }
$b = '{"confirmation":"CONFIRM"}'
$url = "http://192.168.100.128:8080/agent/order-drafts/<draftId>/confirm"
$j1 = Start-Job { Invoke-WebRequest -Uri $url -Method Post -Headers $h -Body $b }
$j2 = Start-Job { Invoke-WebRequest -Uri $url -Method Post -Headers $h -Body $b }
Wait-Job $j1,$j2 | Out-Null
Receive-Job $j1,$j2 | Select-Object StatusCode, Content
```

## G6：收尾

- [ ] 更新 `docs/agent/confirmed-order-operations.md`（实测启动命令/端口/故障表）
- [ ] 更新 `docs/agent/README.md` 与 `docs/agent/release-checklist.md`
- [ ] 更新 `docs/superpowers/tasks/2026-08-24-confirmed-order-agent.md` T6 项（附证据索引）
- [ ] `git diff --check` 通过
- [x] 修改列表按本轮实际记录核对：Agent、hm-api、order-service、user-service 的已记录修复与回归测试 + `docs/**`；`hm-service/**` 零改动
- [ ] 证据归档：S1–S16 响应体/SQL/日志片段集中存放可复核
- [ ] Reviewer 核对，G6 通过，本阶段完成

## 阶段验收门槛

- [ ] G0–G6 全部通过且证据留档
- [x] 离线测试保持 108/108（hm-api 10/10、order-service 15/15、agent-service 83/83）
- [ ] 幂等表唯一约束实测生效（同键重放/冲突/并发三证据）
- [x] Agent 确认链路支付隔离实测（无 PayClient 调用，订单保持 `UNPAID`；不外接真实支付渠道）
- [ ] 审计日志无明文敏感值
- [ ] `hm-service/**` 零改动
