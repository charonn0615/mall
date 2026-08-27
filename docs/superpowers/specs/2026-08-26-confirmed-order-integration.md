# 确认式下单 Agent 第三阶段：基础设施集成规格说明

**状态：** G0、G1、G2、G3、G4、G5 已通过；G6 收尾待完成
**适用项目：** 微服务版本 `hmall`
**前置：** 第二阶段离线测试原基线为 102/102（见 `docs/agent/offline-test-runbook.md`）；本轮完成 Agent Feign、地址归属和过期语义修复并增加回归测试，当前离线回归为 108/108；不接入外部支付渠道。因前置启动时发现 Nacos 共享配置存在编码/内容兼容问题，用户于 2026-08-26 明确授权一次性重新发布 `shared-seata.yaml`、`shared-swagger.yaml`、`shared-amqp.yaml` 的 UTF-8 规范内容；该例外不包含外部支付接入，后续检查仍按只读执行。
**关联文档：** `docs/superpowers/specs/2026-08-24-confirmed-order-agent.md`、`docs/agent/confirmed-order-operations.md`、`docs/agent/offline-test-runbook.md`

## 1. 目标

在真实基础设施上完成确认式下单链路的环境验证，证明：

1. 幂等表迁移正确且唯一约束生效；
2. 六个业务微服务与 `hm-gateway`（排除 `hm-service`）在共享基础设施上协同工作；
3. 开关关闭时四个草稿接口不触发任何订单写操作；
4. 开关开启时，创建草稿 → 确认 → 订单落库全链路正确，且幂等重放、并发、越权、价格/库存变化阻断和支付隔离均与第二阶段规格一致；
5. 审计日志包含草稿状态转换与幂等键哈希，且不泄露明文键与令牌。

本阶段结束后，项目达到"可上线前小流量验证"状态，交付更新后的运行手册与勾选完成的任务清单。

## 2. 非目标与禁止事项

- 不启动 `hm-service`，不修改 `hm-service/**`。
- 不通过绕过校验、手工改库或伪造响应来"让测试通过"；发现缺陷必须保留红灯证据，在实现流程修复对应代码后重新执行门禁。本轮已记录的修复范围为 Agent、公共 Feign、订单幂等和用户异常映射。
- 不执行真实支付、退款或支付回调。
- 除上述用户明确授权的一次性共享配置编码兼容修复外，不向 Nacos 写入或修改共享配置（`shared-jdbc.yaml` 等）；后续阶段假设配置已存在且正确，若仍缺失只记录环境问题。
- 不引入 Testcontainers 或任何新依赖。
- 不删除、不手工修改 `order_idempotency` 表及其历史记录。
- 不在开关关闭状态下调用订单写接口"试试看"。

## 3. 环境拓扑（主环境 = 课程虚拟机 `192.168.100.128`）

| 组件 | 默认地址/端口 | 用途 | 验证命令（虚拟机内或本机带 IP） |
|---|---|---|---|
| MySQL | `192.168.100.128:3306`，root/1234 | 业务库 `hm-user/hm-item/hm-cart/hm-trade/hm-pay` | `mysql -h192.168.100.128 -uroot -p1234 -e "SHOW DATABASES;"` |
| Nacos | `192.168.100.128:8848` | 注册中心 + 共享配置 | `curl http://192.168.100.128:8848/nacos/v1/console/health/readiness` |
| Redis | `192.168.100.128:6379` | 会话 + 订单草稿 | `redis-cli -h 192.168.100.128 ping` → `PONG` |
| RabbitMQ | `192.168.100.128:5672/15672` | 订单延迟消息 | 使用不落盘的已授权管理凭据请求 `http://192.168.100.128:15672/api/overview`，返回 HTTP 200 |
| Seata | `192.168.100.128:8099`（nacos 注册模式） | 全局事务 | 虚拟机内 `netstat -anp | grep 8099`；本机 `telnet 192.168.100.128 8099` |
| user-service | `8086` | 登录/地址 | `curl http://192.168.100.128:8086/v2/api-docs`（老服务存活探针） |
| item-service | `8081` | 商品/库存 | `curl http://192.168.100.128:8081/v2/api-docs`（老服务存活探针） |
| cart-service | `8082` | 购物车 | `curl http://192.168.100.128:8082/v2/api-docs`（老服务存活探针） |
| order-service | `8084` | 订单/幂等提交 | `curl http://192.168.100.128:8084/v2/api-docs`（老服务存活探针） |
| pay-service | `8085` | 支付（只验证不被调用） | `curl http://192.168.100.128:8085/v2/api-docs`（老服务存活探针） |
| agent-service | `8087` | 草稿/确认 | `curl http://192.168.100.128:8087/actuator/health` |
| hm-gateway | `8080` | 网关 JWT 鉴权与路由 | 无 JWT 请求 `/agent/order-drafts/probe-no-jwt`，预期 HTTP 401 |

> 微服务部署在虚拟机内，`bootstrap.yaml` 已默认指向 `192.168.100.128:8848`，
> 通过 Nacos 拉取 `shared-jdbc.yaml`、`shared-seata.yaml`、`shared-amqp.yaml`
> 等共享配置。探测与验证命令可在虚拟机终端执行，也可在 Windows 本机通过
> `192.168.100.128` 访问（MySQL/Redis 加 `-h`）。共享配置只读确认，不再写入。

## 4. 数据库迁移规格

### 4.1 迁移对象

文件：`order-service/src/main/resources/sql/confirmed-order-idempotency.sql`

契约（必须逐项验证）：

- 表名 `order_idempotency`，引擎 InnoDB、字符集 utf8mb4；
- 唯一索引 `uk_order_idempotency_user_key (user_id, idempotency_key)`；
- 普通索引 `idx_order_idempotency_draft (user_id, draft_id)`；
- 脚本使用 `CREATE TABLE IF NOT EXISTS`，**可重复执行**（幂等）；
- 脚本不包含任何 `UPDATE/DELETE` 订单、支付、库存语句。

### 4.2 执行顺序（强制）

1. 备份 `hm-trade`：`mysqldump -uroot -p1234 hm-trade > hm-trade-bak-<日期>.sql`
2. 静态审查脚本内容（对照 4.1 契约）
3. 在 `hm-trade` 执行脚本
4. 验证表结构与索引
5. **先完成迁移，再启动 order-service**（确保 Mapper XML 加载时表已存在）

### 4.3 回滚

- 迁移失败：脚本幂等可重跑；不删表。
- 验证发现表结构不符：记录问题，不手工 DDL 修补，回到实现流程核对脚本。
- 已提交订单：由现有支付流程处理，本阶段不回滚任何订单。

## 5. 服务启动规格

启动顺序（依赖方向）：`user-service → item-service → cart-service → order-service → pay-service → agent-service → hm-gateway`。

每启动一个服务，验证：

1. 进程存活且端口监听；
2. `GET /actuator/health` 返回 UP；
3. Nacos 服务列表出现该服务（`GET http://<nacos>:8848/nacos/v1/ns/instance/list?serviceName=<name>` 返回非空 host 列表）；
4. 日志无 `ERROR` 级启动异常。

任一步失败：停止后续启动，记录证据，回到环境问题排查；**不得跳过失败服务继续**。

## 6. 集成验证场景规格

所有请求经网关（`http://192.168.100.128:8080`）携带 JWT 完成。基础数据：登录用户、购物车商品、收货地址、商品库存以实际库为准，每个场景记录 traceId。

| # | 场景 | 预期 | 关键证据 |
|---|---|---|---|
| S1 | 开关关闭：四接口各调用一次 | 全部 `FEATURE_DISABLED`(503)，订单服务日志无写入 | 响应体 |
| S2 | 登录拿 JWT + 加购 | 200，购物车有商品 | token、cart 响应 |
| S3 | 创建草稿 | 201，`WAITING_CONFIRM`，金额与商品服务一致 | 响应体、traceId |
| S4 | 查询草稿 | 200，状态一致，mobile 脱敏 | 响应体 |
| S5 | 跨用户读取草稿 | 404 `DRAFT_NOT_FOUND` | 响应体 |
| S6 | 改价/下架后确认 | 409 `PRICE_CHANGED`，不产生订单 | 响应体 + order 表查询 |
| S7 | 库存扣减后确认（数量>库存） | 409 `STOCK_CHANGED`，不产生订单 | 响应体 + order 表查询 |
| S8 | 地址越权（他人地址创建草稿） | 403 `ADDRESS_NOT_OWNED` | 响应体 |
| S9 | 首次确认 | 200 `SUBMITTED/UNPAID` + orderId；`order_idempotency` 一行 `SUCCEEDED`；库存扣减一次 | 响应体 + 两条 SQL |
| S10 | 同键重放 | 200，**同一 orderId**；库存**不再次扣减**；幂等表仍一行 | 两次响应 + SQL |
| S11 | 同键不同内容冲突 | 409 `IDEMPOTENCY_CONFLICT` | 响应体 |
| S12 | 并发确认（同草稿双请求） | 至多一个 200，另一个 409 `DRAFT_CONCURRENT`；幂等表一行 | 两次响应 + SQL |
| S13 | 取消草稿 | 200 `CANCELLED`，无订单产生 | 响应体 + SQL |
| S14 | 草稿过期 | 409 `DRAFT_EXPIRED` | 响应体 |
| S15 | 支付隔离 | Agent 确认路径无 PayClient 调用；订单状态仍为未支付；不接入外部真实渠道 | Agent/order/pay-service 日志 |
| S16 | 审计日志 | 含 `draftId/statusTransition/repricingResult/idempotencyKeyHash/orderId`，无明文幂等键与令牌 | agent-service 日志 |

证据要求：每个场景保存响应体与 traceId；S9–S12 必须附 SQL 查询结果
（`SELECT ... FROM order_idempotency` 与库存前后值）。

## 7. 开关与灰度规格

- 部署与只读回归期间 `agent.confirmed-order.enabled=false`（默认）。
- 全部 S1–S8 通过后，才允许将 `AGENT_CONFIRMED_ORDER_ENABLED=true` 注入 agent-service 并重启（或 Nacos 配置刷新，若 agent-service 已接入配置刷新则优先刷新）。
- 开启后依次执行 S2–S16。
- 任何重复订单、金额错误、越权或支付边界异常：**立即把开关置回 false 并重启**，保留现场证据，回到实现流程修复，不继续验证。

## 8. 验收标准

1. 三模块离线测试原基线为 102/102；本轮包含 Agent Feign、地址归属和过期语义回归测试后为 108/108，全绿。
2. 幂等表存在且唯一索引生效（`SHOW INDEX` 验证）。
3. 六个业务服务与网关全部健康且注册到 Nacos，`hm-service` 未启动。
4. S1–S16 全部通过且证据留档。
5. 同键重放只产生一个订单、只扣一次库存（S10 证据）。
6. 并发确认至多一个成功（S12 证据）。
7. Agent 确认路径无 PayClient 调用，订单保持未支付；不接入外部真实支付渠道（S15 证据）。
8. 审计日志无明文幂等键/令牌/密码（S16 证据）。
9. `git diff --check` 通过；本阶段修改列表包含已记录的 Agent、公共 Feign、订单幂等、用户异常映射修复及回归测试与 `docs/**`，且 `hm-service/**` 零改动。
10. `docs/agent/README.md` 与 `docs/agent/release-checklist.md` 已按实际验证结果更新。

## 9. Review Gate 规格

本阶段采用"执行者提供证据 → reviewer 核对通过 → 进入下一阶段"的门禁制，防止错误累积到后期大修。

| Gate | 通过条件 | 证据 | 失败处理 |
|---|---|---|---|
| G0 文档评审 | spec/plan/task 范围一致；验收标准无歧义；回滚路径明确 | 评审记录（本 spec 第 1–8 节逐条确认） | 修订文档后再评审 |
| G1 基础设施 | 五组件探测命令全部通过 | 命令输出 | 记录环境问题，修复后重试 |
| G2 迁移 | 备份完成；脚本静态审查通过；表与双索引存在 | 备份文件名、`SHOW CREATE TABLE` 输出 | 不删表不手改 DDL，回实现流程核对 |
| G3 服务启动 | 六个业务服务与网关健康 + Nacos 注册 + 无 ERROR 日志 | 每服务 health 输出 + 注册列表 | 停止后续启动，排查 |
| G4 开关关闭回归 | S1 + 离线测试重跑；原基线 102/102，本轮回归后 108/108 | S1 响应体 + mvn 汇总 | 修复后重跑 |
| G5 开关开启验证 | S2–S16 全部通过 | 各场景证据（响应 + SQL） | 立即关开关，回实现流程 |
| G6 收尾 | 文档更新完成；`git diff --check` 通过；修改列表仅 `docs/**` | git 输出 | 修订文档 |

执行者与 reviewer 角色分离：执行者（本机终端操作者）只负责执行与取证；
reviewer（本会话）对照本规格逐项核对证据，任一 Gate 不通过即拦截。

### 9.1 当前评审记录（2026-08-26）

- Reviewer 已核对 spec、plan、task 的目标、非目标、执行边界、阶段顺序、回滚路径、迁移契约、S1–S16 场景和 G0–G6 门禁定义，三份文档范围一致。
- 已根据实际环境校准 Seata 地址为 `192.168.100.128:8099`，并将服务数量表述统一为“六个业务微服务与网关”；`hm-service` 仍明确为只读参考且不参与启动与验证。
- 当前 G0 评审结论：**通过**。
- 执行者已报告宿主机到虚拟机 `8848/3306/6379/5672/8099` 五端口均为 `TcpTestSucceeded=True`，且 G1 在宿主机视角成立；第二阶段离线单元测试原基线为 `102/102`。修复后新增 2 个配置/装配回归断言，当前实测为 `104/104`，原始命令输出、共享配置读取结果和测试汇总仍需归档，作为 G1/G4 的可复核证据。
- Reviewer 已完成宿主机只读复核：MySQL 五个业务库存在；Redis PING 返回 `+PONG`；Nacos readiness 返回 HTTP 200；五份共享配置均返回 HTTP 200 且内容非空；Seata `8099` TCP 可达；RabbitMQ 管理端口 `15672` TCP 可达。
- RabbitMQ `/api/overview` 使用执行者提供的已授权管理凭据返回 HTTP 200；凭据未写入仓库、日志或证据文档。
- 当前 G1 评审结论：**通过**。下一步可按 P2 执行幂等表备份、静态审查和迁移。
- G2 已完成：备份文件 `hm-trade-bak-20260826-163632.sql` 生成成功；迁移脚本执行返回 0；`hm-trade.order_idempotency` 的 `SHOW CREATE TABLE` 与 `SHOW INDEX` 均核验成功，表为 InnoDB/utf8mb4，并包含唯一索引 `uk_order_idempotency_user_key` 与普通索引 `idx_order_idempotency_draft`。
- 当前 G2 评审结论：**通过**。迁移过程中未执行订单、支付或库存写操作。
- 2026-08-27 G3 复核：六个业务服务与 `hm-gateway` 均已完成端口监听/Nacos 注册。老服务以 `/v2/api-docs` 作为存活探针，agent-service 以 `/actuator/health` 作为健康探针；网关以有效 Agent 路由的无 JWT 鉴权结果作为探针。
- pay-service 启动日志含 `Tomcat started on port(s): 8085`、`nacos registry ... pay-service ... register finished` 和 `Started PayApplication`；`/v2/api-docs` 返回 200，Nacos 实例健康，未执行支付调用。
- Nacos `gateway-routes.json` 只读结果确认包含 `/agent/** -> lb://agent-service`。旧探针 `/hi` 无对应路由并返回 404；改用 `GET http://127.0.0.1:8080/agent/order-drafts/probe-no-jwt`（无 JWT）返回 401，网关鉴权探针通过。
- G4 前置失败证据：agent-service `/actuator/health` 返回 503，日志显示 Redis 连接 `localhost:6379`；直接调用四个草稿接口均返回 500，日志根因为 `FEATURE_DISABLED` 未被 `CommonExceptionAdvice` 处理。当前开关仍为 `false`，未进入 G5，未执行订单确认、支付扣款或库存修改。
- 当前评审结论：**G3/G4 曾因上述问题阻塞**。修复已回到实现流程完成，并由授权运维补齐网关 Agent 路由；修复后的 G4 定向回归已重新取证。
- 2026-08-27 修复后复核：AgentApplicationTest `3/3`、Agent 全量测试 `80/80`、hm-api `9/9`、order-service `15/15` 均通过；离线脚本汇总 `104`，Failures/Errors 为 `0`。Agent health 为 `200 UP`，四个 S1 接口均返回 HTTP 503，网关访问 `/agent/order-drafts` 在无 JWT 时返回 401，Nacos 路由回读确认包含 `/agent/** -> lb://agent-service`。
- 2026-08-27 Agent Feign 修复后阶段性复核：新增 `AgentApplicationFeignConfigTest` `1/1` 通过；随后新增 Feign 安全日志、地址归属和过期语义断言，最终离线脚本汇总 `108/108`（hm-api `10/10`、order-service `15/15`、agent-service `83/83`），Failures/Errors 为 `0`。正式 `agent-service.jar` 打包成功；`run-offline-tests.ps1` 使用临时 ASCII `X:` SUBST 路径完成全量构建，执行后已解除映射。
- 2026-08-27 G3/G4 最终评审：六个业务服务与网关存活/Nacos 证据齐全，网关无 JWT Agent 探针返回 401；开关恢复 `false` 时四个草稿接口均返回 503，离线测试为 `108/108` 且 Failures/Errors 为 0；order-service 探针期间无新增写入。**G3、G4 通过。**
- 2026-08-27 G5 授权验证：临时开启开关后完成登录、加购、草稿、确认、同键重放、异键冲突、并发确认、取消、S8 地址隔离、S14 自然过期和支付隔离。成功响应均为 `SUBMITTED/UNPAID`；幂等表、订单、库存和购物车状态符合一次提交语义。Agent 日志经 Feign `Logger.Level.NONE` 修复后含 `AGENT_AUDIT` 哈希字段，不含明文幂等键，也没有 Agent PayClient 实际调用。S8 返回 `403 ADDRESS_NOT_OWNED`，S14 返回 `409 DRAFT_EXPIRED`。最终开关恢复 `false`，G4 重新通过；`hm-service` 未启动。
