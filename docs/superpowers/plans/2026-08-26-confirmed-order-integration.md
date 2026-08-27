# 确认式下单 Agent 第三阶段：基础设施集成实施计划

> **For agentic workers:** 按 `docs/superpowers/tasks/2026-08-26-confirmed-order-integration.md` 逐项执行；
> 每个 Gate 的证据必须由执行者提供、reviewer 核对通过后方可进入下一阶段。

**Goal:** 在第二阶段离线测试原基线 102/102 的基础上（前一轮启动配置修复后为 104/104，本轮补齐 Agent Feign、地址归属和过期语义后的最终回归为 108/108），启动真实基础设施与微服务（排除 `hm-service`），完成幂等表迁移、开关关闭回归、开关开启后的全链路集成验证与文档收尾，使项目达到可小流量上线验证状态。

**执行边界（与第二阶段 plan 相同的硬约束）：**

1. 本阶段不接入新业务能力；若集成门禁暴露实现缺陷，允许在保留证据后修复对应的 Agent、公共契约、订单幂等或用户异常映射代码，并重新执行 G4/G5。
2. `hm-service/**` 是只读参考目录，不得启动、修改或参与任何验证。
3. 执行顺序严格为：基础设施 → 迁移 → 服务启动 → 开关关闭回归 → 开关开启验证 → 收尾；Gate 不过不得跳步。
4. 所有写操作（迁移、确认下单）执行前先备份或确认可回滚（关闭开关即可止血）。
5. 开关保持 `false` 直到 G4 通过；任何异常第一步都是关开关。

**角色分工：**

| 角色 | 承担者 | 职责 |
|---|---|---|
| 执行者 | 用户本机终端 | 执行命令、收集证据（响应体/日志/SQL 输出） |
| Reviewer | 本会话 | 对照 spec 逐项核对证据，把关 Gate，拦截不符合项 |

---

## 阶段 P0：文档评审（Gate G0）

**输入：** `docs/superpowers/specs/2026-08-26-confirmed-order-integration.md`、本 plan、`docs/superpowers/tasks/2026-08-26-confirmed-order-integration.md`

**步骤：**

1. 逐条评审 spec 第 1–9 节：目标、非目标、拓扑、迁移契约、启动顺序、16 个验证场景、验收标准、Gate 定义。
2. 确认三份文档一致：task 的每一项都能映射到 plan 的阶段与 spec 的验收条款。
3. 确认回滚路径：任何阶段异常的第一动作都是"停止 + 关闭开关 + 留证据"。
4. 静态检查：确认文档无占位符、无自相矛盾的端口/命令。

**Gate G0 通过标准：** 三份文档无歧义、范围一致、回滚明确，reviewer 书面确认。

**失败处理：** 修订文档后重新评审。

---

## 阶段 P1：基础设施启动（Gate G1）

**步骤：**

1. 探测五组件（主环境 = 课程虚拟机 `192.168.100.128`，命令见 spec 第 3 节表格）：
   - MySQL：`mysql -h192.168.100.128 -uroot -p1234 -e "SHOW DATABASES;"`，确认五个业务库存在；
   - Nacos：`curl http://192.168.100.128:8848/nacos/v1/console/health/readiness`；
   - Redis：`redis-cli -h 192.168.100.128 ping`；
   - RabbitMQ：使用不落盘的已授权管理凭据请求 `http://192.168.100.128:15672/api/overview`，应返回 HTTP 200；
   - Seata：虚拟机内 `netstat -anp | grep 8099` 或本机 `telnet 192.168.100.128 8099`。
2. 未运行的组件按课程方式启动（`docker start <name>` 或 `docker run`，命令见 `docs/agent/confirmed-order-operations.md`）。
3. 确认 Nacos 上共享配置存在（`shared-jdbc.yaml`、`shared-seata.yaml`、`shared-amqp.yaml`、`shared-log.yaml`、`shared-swagger.yaml`）。除已记录且获用户授权的一次性 UTF-8 兼容修复外，只读检查，不再写入。

**Gate G1 通过标准：** 五个探测命令全部成功；五个业务库可连接；共享配置可读取。

**失败处理：** 记录环境问题（组件缺失/配置缺失/密码不符），修复后重试；不擅自修改共享配置内容，不改服务代码适配。已发生的用户授权 UTF-8 兼容修复必须在证据中单独标注。

---

## 阶段 P2：幂等表迁移（Gate G2）

**步骤：**

1. 备份：`mysqldump -h192.168.100.128 -uroot -p1234 hm-trade > hm-trade-bak-YYYYMMDD.sql`
2. 静态审查脚本 `order-service/src/main/resources/sql/confirmed-order-idempotency.sql`：
   - 只有 `CREATE TABLE IF NOT EXISTS`；
   - 无 UPDATE/DELETE 语句；
   - 唯一索引与普通索引齐全。
3. 执行：`mysql -h192.168.100.128 -uroot -p1234 hm-trade < order-service/src/main/resources/sql/confirmed-order-idempotency.sql`
4. 验证：
   - `SHOW CREATE TABLE hm-trade.order_idempotency;`
   - `SHOW INDEX FROM hm-trade.order_idempotency;`（两条索引）
5. 可重复性验证（可选）：再次执行脚本，应无报错。

**Gate G2 通过标准：** 备份文件存在；表结构与 4.1 契约逐项一致；两条索引存在。

**失败处理：** 不删表、不手工 DDL；记录证据并回到实现流程核对脚本。

---

## 阶段 P3：微服务启动（Gate G3）

**步骤（逐个服务，禁止并行跳过）：**

1. 按依赖顺序启动：`user-service(8086) → item-service(8081) → cart-service(8082) → order-service(8084) → pay-service(8085) → agent-service(8087) → hm-gateway(8080)`。
2. 每个服务启动后立即验证：
   - 老服务使用 `curl http://192.168.100.128:<port>/v2/api-docs` → HTTP 200；agent-service 使用 `/actuator/health` → `{"status":"UP"}`；
   - Nacos 注册：`curl "http://192.168.100.128:8848/nacos/v1/ns/instance/list?serviceName=<service-name>"` 返回非空；
   - 该服务日志无 ERROR。
3. 全部启动后验证网关：无 JWT 请求 `http://192.168.100.128:8080/agent/order-drafts/probe-no-jwt`，预期 HTTP 401；`/hi` 不作为探针，因为当前无对应路由。
4. 确认 `hm-service` 端口 8080 未被单体占用（网关占用 8080 即证明）。

**启动方式建议：** IDE 逐个 Run（模块 `*Application`）或 `mvn -pl <module> spring-boot:run`；启动 agent-service 前必须已确认 order-service 的 Mapper XML 加载正常（日志无 mapper 绑定异常；`POST /orders/confirmed-submissions` 路由存在）。

**Gate G3 通过标准：** 六个业务服务存活探针返回 200、agent-service health 为 UP；Nacos 实例列表含六个业务服务与网关；网关有效 Agent 路由的无 JWT 探针返回 401；支付仅验证启动/注册/存活，不执行支付。

**失败处理：** 停止后续启动；记录失败服务日志；按环境问题排查（端口占用/配置缺失/依赖未起）。

**当前执行记录（2026-08-27）：** pay-service 已以 JDK 17 兼容运行参数启动，`/v2/api-docs` 返回 200、Nacos 实例健康且未执行支付；六个业务服务与网关已统一完成存活/Nacos 验证。网关 `/hi` 仍是无对应路由的 404，已改用有效 Agent 鉴权探针，无 JWT 返回 401。G3、G4 已通过；G5 已按授权完成确认、幂等、并发、隔离和支付边界验证。

---

## 阶段 P4：开关关闭回归（Gate G4）

**步骤：**

1. 确认 agent-service 以默认配置启动（`agent.confirmed-order.enabled=false`）。
2. 执行场景 S1：四个草稿接口（create/get/confirm/cancel）各调用一次，全部返回 `FEATURE_DISABLED`(503)。
3. 确认期间 order-service 无任何新写入（日志无 `submitConfirmedOrder` 调用）。
4. 回归离线测试：`powershell -ExecutionPolicy Bypass -File docs\agent\run-offline-tests.ps1`，原基线为 102/102；包含启动配置、Agent Feign、地址归属、过期语义和安全日志断言后为 108/108。

**Gate G4 通过标准：** S1 四个 503 + order-service 无写入 + 离线测试无失败；原基线 102/102，包含启动配置、Agent Feign、地址归属、过期语义和安全日志断言后为 108/108。

**失败处理：** 若接口未返回 FEATURE_DISABLED（开关未生效），检查环境变量注入与重启；若离线测试回退，回到第二阶段修复。

**最终取证（2026-08-27）：** 开关恢复为 `false`；create/get/confirm/cancel 四个接口均为 HTTP 503 `FEATURE_DISABLED`；order-service 日志无新增写入；离线测试 `108/108`，Failures/Errors=0。脚本使用临时 `X:` SUBST ASCII 路径完成稳定全量构建与测试，执行后已解除映射。

---

## 阶段 P5：开关开启与全链路验证（Gate G5）

**本轮执行边界：** 用户已允许真实确认下单；支付没有外接真实渠道，因此只验证订单提交后的 `UNPAID` 与 Agent 支付隔离；仍不启动或修改 `hm-service`。

**步骤：**

1. 以 `AGENT_CONFIRMED_ORDER_ENABLED=true` 重启 agent-service（或 Nacos 配置刷新，若已接入）。
2. 确认开关生效：再次调用 create 应不再返回 FEATURE_DISABLED（返回 201 或正常业务错误）。
3. 按 spec 场景顺序执行 S2–S16，逐场景保存证据：
   - S2 登录加购：`POST /users/login` 拿 JWT → `POST /carts` 加购；
   - S3 建草稿：`POST /agent/order-drafts`（经网关，带 `Authorization`）；
   - S4/S5/S13/S14 查询、越权、取消、过期；
   - S6/S7/S8 变化阻断（改价/减库存/换地址后确认）；
   - S9–S12 确认/重放/冲突/并发（并发用两个并行请求，见 task 文档命令）；
   - S15 支付隔离（验证后查 pay-service 日志）；
   - S16 审计（查 agent-service 日志 `AGENT_AUDIT`）。
4. 关键 SQL 证据（S9–S12）：`SELECT id, user_id, draft_id, idempotency_key, order_id, result_status FROM order_idempotency;` 与库存前后值。

**Gate G5 通过标准：** S2–S16 全部符合 spec 预期表；幂等表行数与断言一致；无重复订单、无越权；Agent 确认路径无 PayClient 调用且订单保持未支付。

**失败处理（最重要）：** 任何一项不符合 → **立即将开关置回 false 并重启 agent-service**，保留全部证据，回到实现流程修复；修复后重新从 G4 开始。不带着已知缺陷继续验证。

**本轮 G5 结果（2026-08-27）：** 临时开关为 `true` 时完成登录、加购、草稿、确认、同键重放、异键冲突、并发确认、取消、S8 地址隔离、S14 自然过期和支付隔离。成功结果均为 `SUBMITTED/UNPAID`；数据库核验幂等表一行、库存每个草稿只扣一次、购物车确认后清空。修复了 Seata 不接受更新主键的幂等 upsert、JDBC 生成主键未回填、Agent 重放缺少幂等键哈希、过期草稿无法区分和 user-service 地址异常未被统一处理的问题。另将 Feign 默认日志级别从 `FULL` 改为 `NONE`，避免明文键进入日志；离线回归为 `108/108`。S8 返回 `403 ADDRESS_NOT_OWNED`，S14 返回 `409 DRAFT_EXPIRED`。最终开关已恢复 `false`，G4 已重新通过。正式 `agent-service.jar` 已用 `mvn -pl user-service,agent-service -am package -DskipTests` 构建成功。

---

## 阶段 P6：收尾（Gate G6）

**步骤：**

1. 更新 `docs/agent/confirmed-order-operations.md`：按实际验证结果修订启动命令、端口、迁移步骤与故障表。
2. 更新 `docs/agent/README.md` 与 `docs/agent/release-checklist.md`：勾选已实测项，注明验证日期与证据位置。
3. 更新 `docs/superpowers/tasks/2026-08-24-confirmed-order-agent.md` 的 T6 项为完成（附证据索引）。
4. `git diff --check`；确认修改列表仅 `docs/**`。
5. 汇总证据清单：spec 第 6 节 16 场景的响应体、SQL、日志片段归档位置。

**Gate G6 通过标准：** 文档与实际一致；`git diff --check` 干净；仅包含已记录的 Agent Feign 配置/回归测试与文档改动；`hm-service/**` 零改动；证据齐全可复核。

---

## 完成定义

- G0–G6 全部通过，Gate 证据留档。
- S1–S16 场景全部通过，幂等与并发断言成立。
- 离线测试原基线 102/102；包含启动配置、Agent Feign、地址归属、过期语义和安全日志回归断言后保持全绿 108/108。
- 修改列表仅包含本轮已记录的 Agent、公共 Feign、订单幂等、用户异常映射修复及其测试与 `docs/**`，`hm-service/**` 无改动。
- 运行手册、README、release checklist 与实测一致。
