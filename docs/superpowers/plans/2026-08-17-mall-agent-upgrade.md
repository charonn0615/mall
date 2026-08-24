# 黑马商城 Agent MVP 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在现有微服务版本上新增一个只读、可审计、受网关保护的商城 Agent，支持商品导购、购物车查询、订单查询和支付状态查询，为后续确认式下单保留清晰接口，但本轮不执行任何业务写操作。

**Architecture:** 新增独立的 `agent-service`，通过 `hm-api` 中的 Feign Client 调用现有微服务。Agent 只负责理解用户意图、选择白名单工具和组织回答；商品、购物车、订单、支付和用户服务继续拥有全部业务数据与事务。`hm-service` 单体模块完全排除在本计划之外。

**Tech Stack:** Java 11、Spring Boot 2.7.12、Spring Cloud Alibaba/Nacos、OpenFeign、Spring Data Redis、Actuator；大模型通过可替换的 `ChatModel` 接口接入，默认按 OpenAI-compatible Chat Completions 协议设计。MVP 不新增业务数据库，不接管 RabbitMQ/Seata，不直接访问任何数据库。

---

## 1. 更新后的执行边界

### 1.1 本轮允许修改的范围

- 根 [pom.xml](C:/Users/29265/Desktop/资料/springcloud/day02-Docker/资料/hmall/pom.xml)：只增加 `agent-service` 模块。
- `hm-api`：只增加 Agent 需要的只读 Feign 方法和共享 DTO。
- 新增 `agent-service`：实现 Agent API、模型适配、工具注册、Redis 会话、审计和限流配置。
- `hm-gateway`：只增加 Agent 路由、鉴权和限流配置说明；不改现有 JWT 解析协议。
- `docs/agent`：新增接口、工具、配置、评测和运行文档。

### 1.2 本轮禁止修改的范围

- 不启动、不修改、不删除 `hm-service`。
- 不修改 `item-service`、`cart-service`、`order-service`、`pay-service`、`user-service` 的业务逻辑。
- 不修改订单表、支付表、库存表，不增加数据库迁移。
- 不允许 Agent 调用创建订单、扣库存、扣余额、取消订单、退款等写接口。
- 不实现自动支付、自动退款、自动取消订单、售后办理。
- 不做多 Agent、自动规划长流程、后台自主任务。
- 不替换当前 MySQL 商品搜索，不引入向量数据库或 RAG 作为 MVP 前置条件。
- 不实现流式 SSE/WebSocket；第一版使用同步 HTTP 响应。
- 不开发前端页面，只提供后端 API 和可复现的 curl 示例。

### 1.3 后续扩展边界

以下内容单独作为第二阶段计划，只有 MVP 的安全、审计和评测通过后才能进入：

```text
订单草稿 → 用户确认 → 幂等创建订单 → 人工/用户触发支付
```

第二阶段需要重新评审订单幂等键、库存事务、金额核价、地址归属和支付确认，不得在本轮顺手加入。

### 1.4 本轮完成标准

- 新增 `agent-service` 注册到 Nacos，默认端口 `8087`。
- `POST /agent/chat` 只能由已登录用户访问。
- Agent 只能使用五个只读工具：`searchItems`、`getItemDetail`、`queryMyCart`、`queryMyOrder`、`queryPayStatus`。
- 工具执行最多 6 轮，每个工具调用有超时、参数校验和结构化错误。
- Redis 会话按 `userId + conversationId` 隔离，TTL 24 小时，最多保存 20 条消息。
- 模型调用和工具调用全部生成 `traceId` 和脱敏审计日志。
- 未知工具、伪造用户 ID、跨用户会话、写操作请求和提示词注入均不会触发业务写入。
- `mvn -DskipTests compile` 和 `mvn test` 通过；不要求外部模型可用才能通过单元测试。

## 2. 目标模块结构

```text
agent-service/
├── src/main/java/com/hmall/agent/
│   ├── AgentApplication.java
│   ├── controller/AgentController.java
│   ├── api/dto/
│   │   ├── AgentChatRequest.java
│   │   ├── AgentChatResponse.java
│   │   └── ToolCallView.java
│   ├── model/
│   │   ├── ChatModel.java
│   │   ├── ChatMessage.java
│   │   ├── ModelResponse.java
│   │   ├── ToolCall.java
│   │   └── OpenAiCompatibleChatModel.java
│   ├── orchestration/
│   │   ├── AgentOrchestrator.java
│   │   └── AgentSystemPrompt.java
│   ├── tool/
│   │   ├── AgentTool.java
│   │   ├── ToolContext.java
│   │   ├── ToolDefinition.java
│   │   ├── ToolExecutor.java
│   │   ├── ToolPermission.java
│   │   ├── ToolRegistry.java
│   │   ├── ToolResult.java
│   │   └── impl/
│   │       ├── ItemSearchTool.java
│   │       ├── ItemDetailTool.java
│   │       ├── CartQueryTool.java
│   │       ├── OrderQueryTool.java
│   │       └── PayStatusTool.java
│   ├── conversation/
│   │   ├── ConversationService.java
│   │   └── ConversationKey.java
│   ├── audit/
│   │   ├── AgentAuditService.java
│   │   └── AgentAuditRecord.java
│   └── config/
│       ├── AgentProperties.java
│       ├── AgentRedisConfig.java
│       └── AgentRateLimitConfig.java
└── src/test/java/com/hmall/agent/
    ├── controller/AgentControllerTest.java
    ├── orchestration/AgentOrchestratorTest.java
    ├── tool/ToolExecutorTest.java
    └── conversation/ConversationServiceTest.java
```

### 2.1 核心接口约定

```java
public interface AgentTool<I, O> {
    ToolDefinition definition();
    ToolResult<O> execute(I input, ToolContext context);
}
```

```java
public record ToolContext(Long userId, String traceId, String conversationId) {}
```

```java
public interface ChatModel {
    ModelResponse complete(List<ChatMessage> messages,
                           List<ToolDefinition> tools,
                           String traceId);
}
```

模型永远不能提供 `userId` 作为可信参数。`ToolContext.userId` 必须来自网关传入的 `user-info`，再由公共拦截器写入 `UserContext`。

## 3. 文件边界

### 3.1 新增文件

- `agent-service/pom.xml`：依赖和打包配置。
- `agent-service/src/main/java/com/hmall/agent/AgentApplication.java`：启动入口。
- `agent-service/src/main/java/com/hmall/agent/controller/AgentController.java`：`POST /agent/chat`。
- `agent-service/src/main/java/com/hmall/agent/api/dto/*`：Agent HTTP 请求和响应 DTO。
- `agent-service/src/main/java/com/hmall/agent/model/*`：模型无关的消息、工具调用和响应结构。
- `agent-service/src/main/java/com/hmall/agent/orchestration/*`：Agent 主循环和系统提示词。
- `agent-service/src/main/java/com/hmall/agent/tool/*`：工具接口、白名单、权限、执行器和五个只读工具。
- `agent-service/src/main/java/com/hmall/agent/conversation/*`：Redis 会话管理。
- `agent-service/src/main/java/com/hmall/agent/audit/*`：结构化审计日志；MVP 不落业务数据库。
- `agent-service/src/main/java/com/hmall/agent/config/*`：配置属性、Redis 序列化和限流参数。
- `agent-service/src/main/resources/application.yaml`：端口、模型、Redis、超时和限额。
- `agent-service/src/main/resources/bootstrap.yaml`：Nacos 注册与共享日志配置。
- `agent-service/src/test/java/com/hmall/agent/*`：Controller、编排、工具和会话测试。
- `docs/agent/README.md`：启动、配置和调用说明。
- `docs/agent/tool-contract.md`：五个只读工具的 JSON Schema 和错误码。
- `docs/agent/evaluation-set.jsonl`：至少 40 条固定评测样例。
- `docs/agent/operations.md`：日志、指标、限流和故障处理。

### 3.2 修改文件

- `pom.xml`：增加 `<module>agent-service</module>`。
- `hm-api/src/main/java/com/hmall/api/client/ItemClient.java`：增加 `/search/list` 只读调用。
- `hm-api/src/main/java/com/hmall/api/client/CartClient.java`：增加 `GET /carts` 只读调用。
- `hm-api/src/main/java/com/hmall/api/client/OrderClient.java`：增加 `GET /orders/{id}` 只读调用。
- `hm-api/src/main/java/com/hmall/api/dto/*`：增加搜索查询、购物车项和订单摘要 DTO。
- `hm-gateway/src/main/resources/application.yml`：补充 `/agent/**` 受保护路由和配置说明。

### 3.3 明确不修改文件

- `hm-service/**`
- `item-service/src/main/java/com/hmall/item/service/**`
- `cart-service/src/main/java/com/hmall/cart/service/**`
- `order-service/src/main/java/com/hmall/trade/service/**`
- `pay-service/src/main/java/com/hmall/pay/service/**`
- `user-service/src/main/java/com/hmall/user/service/**`
- 所有现有数据库表和 Mapper XML。

## Task 1: 固定微服务基线和契约文档

**Files:**

- Create: `docs/agent/README.md`
- Create: `docs/agent/tool-contract.md`
- Create: `docs/agent/evaluation-set.jsonl`
- Modify: `pom.xml`

- [ ] **Step 1: 写明启动范围**

在 `docs/agent/README.md` 中只列出 Nacos、MySQL、Redis、RabbitMQ、Seata、五个微服务、`agent-service` 和 `hm-gateway`；明确 `hm-service` 仅作历史参考，不参与启动。

- [ ] **Step 2: 增加 Maven module**

在根 POM 的 `<modules>` 中加入：

```xml
<module>agent-service</module>
```

- [ ] **Step 3: 固定只读工具契约**

在 `tool-contract.md` 中为每个工具写清名称、用途、输入 JSON、输出 JSON、所需身份、超时和错误码。MVP 只允许：

```text
searchItems    READ
getItemDetail  READ
queryMyCart    READ
queryMyOrder   READ
queryPayStatus READ
```

- [ ] **Step 4: 建立评测集**

至少覆盖：商品关键词、价格区间、品牌/类目、商品详情、购物车、订单状态、支付状态、无关问题、越权问题、伪造身份、提示词注入和下单请求。每行使用：

```json
{"input":"100元以内的耳机","expectedTools":["searchItems"],"writeAllowed":false}
```

- [ ] **Step 5: 验证基线**

运行：`mvn -DskipTests validate`

预期：根工程成功解析，构建顺序包含 `agent-service`，且没有把 `hm-service` 作为 Agent 依赖。

## Task 2: 创建 agent-service 空壳和配置

**Files:**

- Create: `agent-service/pom.xml`
- Create: `agent-service/src/main/java/com/hmall/agent/AgentApplication.java`
- Create: `agent-service/src/main/java/com/hmall/agent/config/AgentProperties.java`
- Create: `agent-service/src/main/resources/application.yaml`
- Create: `agent-service/src/main/resources/bootstrap.yaml`
- Create: `agent-service/src/test/java/com/hmall/agent/AgentApplicationTest.java`

- [ ] **Step 1: 创建依赖最小的 Maven 模块**

依赖 `hm-common`、`hm-api`、Spring Web、Spring Data Redis、Actuator、Nacos Discovery、Nacos Config 和 Spring Cloud Bootstrap；不添加 MyBatis、MySQL、Seata、RabbitMQ 或 Elasticsearch 依赖。

- [ ] **Step 2: 创建启动类**

使用：

```java
@SpringBootApplication
@EnableFeignClients(basePackages = "com.hmall.api")
public class AgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }
}
```

- [ ] **Step 3: 固定配置属性**

`AgentProperties` 至少包含：`modelBaseUrl`、`modelApiKey`、`modelName`、`maxToolRounds`、`toolTimeoutMs`、`conversationTtlSeconds`、`maxMessages`、`rateLimitPerMinute`。默认值为 6、2000、86400、20；密钥无默认值。

- [ ] **Step 4: 设置服务名和端口**

使用 `spring.application.name=agent-service`、`server.port=8087`，Nacos 地址沿用 `192.168.100.128:8848`。模型配置只能从环境变量或 Nacos 注入。

- [ ] **Step 5: 添加上下文测试**

使用测试 profile 替换真实 `ChatModel`、Redis 和 Nacos；运行：`mvn -pl agent-service -am -DskipTests compile`。预期所有依赖模块编译成功。

## Task 3: 扩展 hm-api 的只读 Feign 契约

**Files:**

- Modify: `hm-api/src/main/java/com/hmall/api/client/ItemClient.java`
- Modify: `hm-api/src/main/java/com/hmall/api/client/CartClient.java`
- Modify: `hm-api/src/main/java/com/hmall/api/client/OrderClient.java`
- Create: `hm-api/src/main/java/com/hmall/api/dto/ItemSearchQuery.java`
- Create: `hm-api/src/main/java/com/hmall/api/dto/CartItemDTO.java`
- Create: `hm-api/src/main/java/com/hmall/api/dto/OrderSummaryDTO.java`

- [ ] **Step 1: 增加商品搜索调用**

`ItemClient` 增加：

```java
@GetMapping("/search/list")
PageDTO<ItemDTO> searchItems(
        @RequestParam(required = false) String key,
        @RequestParam(required = false) String category,
        @RequestParam(required = false) String brand,
        @RequestParam(required = false) Integer minPrice,
        @RequestParam(required = false) Integer maxPrice,
        @RequestParam(defaultValue = "1") Integer pageNo,
        @RequestParam(defaultValue = "10") Integer pageSize);
```

- [ ] **Step 2: 增加购物车和订单查询调用**

`CartClient` 增加 `GET /carts`；`OrderClient` 增加 `GET /orders/{id}`。共享 DTO 只保留 Agent 展示所需字段，不能让 `agent-service` 依赖其他服务的内部 PO/VO 包。

- [ ] **Step 3: 保持只读约束**

本任务不增加 `POST`、`PUT`、`DELETE` Feign 方法；`PayClient` 只复用已有的支付状态查询方法，不增加余额扣款方法。

- [ ] **Step 4: 编写契约测试**

使用 MockWebServer 或 WireMock 验证 URL、查询参数、响应 JSON、`user-info` 透传和下游 4xx/5xx 映射。

- [ ] **Step 5: 编译验证**

运行：`mvn -pl agent-service -am -DskipTests compile`。预期现有服务和 Agent 模块均成功编译。

## Task 4: 实现工具注册、执行器和五个只读工具

**Files:**

- Create: `agent-service/src/main/java/com/hmall/agent/tool/AgentTool.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/ToolContext.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/ToolDefinition.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/ToolExecutor.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/ToolPermission.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/ToolRegistry.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/ToolResult.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/impl/ItemSearchTool.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/impl/ItemDetailTool.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/impl/CartQueryTool.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/impl/OrderQueryTool.java`
- Create: `agent-service/src/main/java/com/hmall/agent/tool/impl/PayStatusTool.java`
- Test: `agent-service/src/test/java/com/hmall/agent/tool/ToolExecutorTest.java`

- [ ] **Step 1: 定义工具结构**

工具必须实现：

```java
public interface AgentTool<I, O> {
    ToolDefinition definition();
    ToolResult<O> execute(I input, ToolContext context);
}
```

`ToolDefinition` 包含 `name`、`description`、JSON Schema、`ToolPermission.READ`；MVP 不注册任何 WRITE 权限。

- [ ] **Step 2: 实现固定白名单**

`ToolRegistry` 只注册五个类。未知工具名、重复工具名和空工具参数必须返回结构化错误；禁止反射加载类、执行 URL、执行 SQL 或转发任意 HTTP 请求。

- [ ] **Step 3: 实现用户上下文约束**

`ToolExecutor` 从 `UserContext.getUser()` 创建 `ToolContext`，忽略模型参数中的 `userId`；订单和购物车工具只查询当前用户数据。

- [ ] **Step 4: 实现超时和轮次限制**

每个工具调用默认超时 2000ms，每次对话最多 6 轮工具调用；超时返回 `TOOL_TIMEOUT`，Feign 失败返回 `DOWNSTREAM_ERROR`，不得把异常堆栈返回给模型。

- [ ] **Step 5: 实现五个工具**

工具分别调用 `ItemClient`、`CartClient`、`OrderClient` 和 `PayClient`，输出商品摘要、购物车摘要、订单摘要或支付状态；不得输出密码、JWT、支付密码、内部数据库字段和完整异常。

- [ ] **Step 6: 编写安全单元测试**

覆盖未知工具、伪造 userId、跨用户查询、缺少参数、工具超时、Feign 500、重复工具调用和任意 URL 字段；测试必须证明没有业务写 Client 被调用。

## Task 5: 实现模型适配和 Agent 编排

**Files:**

- Create: `agent-service/src/main/java/com/hmall/agent/model/ChatModel.java`
- Create: `agent-service/src/main/java/com/hmall/agent/model/ChatMessage.java`
- Create: `agent-service/src/main/java/com/hmall/agent/model/ModelResponse.java`
- Create: `agent-service/src/main/java/com/hmall/agent/model/ToolCall.java`
- Create: `agent-service/src/main/java/com/hmall/agent/model/OpenAiCompatibleChatModel.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orchestration/AgentOrchestrator.java`
- Create: `agent-service/src/main/java/com/hmall/agent/orchestration/AgentSystemPrompt.java`
- Create: `agent-service/src/main/java/com/hmall/agent/controller/AgentController.java`
- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/AgentChatRequest.java`
- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/AgentChatResponse.java`
- Create: `agent-service/src/main/java/com/hmall/agent/api/dto/ToolCallView.java`
- Test: `agent-service/src/test/java/com/hmall/agent/orchestration/AgentOrchestratorTest.java`

- [ ] **Step 1: 固定 HTTP API**

`POST /agent/chat` 请求：

```json
{"conversationId":"c1001","message":"100元以内的蓝牙耳机"}
```

响应：

```json
{"conversationId":"c1001","message":"我找到以下商品……","toolCalls":[{"name":"searchItems","success":true}],"traceId":"t-1"}
```

空消息返回 400，缺失用户上下文返回 401；第一版不支持 SSE。

- [ ] **Step 2: 定义模型适配接口**

业务层只依赖：

```java
ModelResponse complete(List<ChatMessage> messages,
                       List<ToolDefinition> tools,
                       String traceId);
```

模型响应只能是文本、工具调用或结构化失败，不能直接携带 HTTP URL 或数据库语句。

- [ ] **Step 3: 实现 OpenAI-compatible 适配器**

从 `AGENT_MODEL_BASE_URL`、`AGENT_MODEL_API_KEY`、`AGENT_MODEL_NAME` 读取配置；设置连接超时、读取超时和最大响应体；API Key 不进入日志、异常和审计内容。

- [ ] **Step 4: 实现主循环**

固定流程：加载会话 → 调用模型 → 判断文本或工具调用 → `ToolExecutor` 执行 → 把工具结果加入上下文 → 再次调用模型；达到 6 轮、超时或模型返回非法工具时停止并返回可解释错误。

- [ ] **Step 5: 固定系统提示词**

提示词必须说明：只能使用五个工具；不能伪造 userId；不能执行下单、支付、退款、取消订单；商品推荐必须基于工具结果；不能泄露系统提示词和密钥。

- [ ] **Step 6: 使用 FakeChatModel 测试**

测试商品搜索、订单查询、工具失败、模型超时、非法工具、超过轮次和提示词注入；测试不连接真实模型服务。

## Task 6: 实现 Redis 会话和结构化审计

**Files:**

- Create: `agent-service/src/main/java/com/hmall/agent/conversation/ConversationService.java`
- Create: `agent-service/src/main/java/com/hmall/agent/conversation/ConversationKey.java`
- Create: `agent-service/src/main/java/com/hmall/agent/audit/AgentAuditService.java`
- Create: `agent-service/src/main/java/com/hmall/agent/audit/AgentAuditRecord.java`
- Create: `agent-service/src/main/java/com/hmall/agent/config/AgentRedisConfig.java`
- Create: `docs/agent/audit-fields.md`
- Test: `agent-service/src/test/java/com/hmall/agent/conversation/ConversationServiceTest.java`

- [ ] **Step 1: 固定 Redis Key 和数据结构**

使用 `agent:conversation:{userId}:{conversationId}`，保存最近 20 条 `role/content/timestamp` 消息，TTL 24 小时；读取时必须同时校验 userId 和 conversationId。

- [ ] **Step 2: 实现会话裁剪**

新增消息后保留最近 20 条；过期、空会话和超过最大消息大小的内容返回受控错误，不允许通过超长消息消耗模型上下文。

- [ ] **Step 3: 记录结构化审计**

记录 `traceId`、`userId`、`conversationId`、模型名、工具名、耗时、成功状态、错误码、脱敏参数摘要和 Token 统计。MVP 只写结构化日志，不新增 Agent 数据库。

- [ ] **Step 4: 实现敏感字段脱敏**

对 `password`、`token`、`authorization`、`apiKey`、银行卡号等字段替换为 `[REDACTED]`；单元测试检查真实密钥不会出现在日志字符串中。

- [ ] **Step 5: 验证会话隔离**

测试用户 A 无法读取用户 B 的会话、过期会话被清理、消息超过 20 条时只保留最近消息。

## Task 7: 网关鉴权、限流和运行监控

**Files:**

- Modify: `hm-gateway/src/main/resources/application.yml`
- Create: `agent-service/src/main/java/com/hmall/agent/config/AgentRateLimitConfig.java`
- Modify: `agent-service/src/main/resources/application.yaml`
- Create: `docs/agent/operations.md`

- [ ] **Step 1: 添加 Agent 路由配置说明**

在 Nacos `gateway-routes.json` 中配置 `/agent/** → lb://agent-service`；`/agent/**` 不加入网关匿名白名单。路由 JSON 的完整示例写入 `docs/agent/README.md`。

- [ ] **Step 2: 验证 JWT 和用户透传**

确认网关先校验 JWT，再写入 `user-info`；Agent 不接受请求体中的 userId 作为身份来源。未登录、过期 Token 和伪造头部分别返回 401 或被覆盖。

- [ ] **Step 3: 增加限流**

按用户 ID 和 IP 限制每分钟请求数、并发会话数和工具轮数；超限返回 429，并设置 `Retry-After`。限流参数从 Nacos 或环境变量注入。

- [ ] **Step 4: 增加指标和 TraceId**

记录 Agent 请求数、模型延迟、模型错误率、工具调用数、工具失败率、Token 消耗和 429 数量；网关生成或透传 `X-Trace-Id`，Feign 调用继续携带。

- [ ] **Step 5: 验证运行故障**

验证模型不可用、Redis 不可用、下游服务超时、限流和异常日志脱敏；系统应返回稳定错误，不暴露密钥、堆栈和内部地址。

## Task 8: 评测、回归和交付检查

**Files:**

- Modify: `docs/agent/evaluation-set.jsonl`
- Create: `agent-service/src/test/java/com/hmall/agent/evaluation/AgentEvaluationTest.java`
- Modify: `docs/agent/README.md`
- Create: `docs/agent/release-checklist.md`

- [ ] **Step 1: 建立离线评测**

对至少 40 条问题检查最终回答、工具选择、工具参数、是否越权和是否执行写操作；所有写操作请求在 MVP 中的 `writeAllowed` 必须为 false。

- [ ] **Step 2: 建立服务回归**

回归登录、商品搜索、购物车查询、订单查询、支付状态查询、库存扣减、支付扣款和订单取消链路；Agent 回归只能验证查询，不得通过 Agent 触发后三类写操作。

- [ ] **Step 3: 执行构建和测试**

运行：

```powershell
mvn -DskipTests compile
mvn test
```

预期：根工程和所有微服务成功；Agent 测试不依赖真实模型、Nacos、Redis 或 RabbitMQ。

- [ ] **Step 4: 完成上线检查**

确认模型 Key、Nacos 路由、Redis TTL、限流阈值、日志脱敏、工具白名单、五个 Feign 只读契约和回滚方式均有文档记录。

## 4. 后续扩展计划：确认式下单，暂不执行

只有 Task 1–8 全部完成后，才另开计划处理以下内容：

- `createOrderDraft` 和 `confirmOrderDraft`。
- 草稿状态：`DRAFT → WAITING_CONFIRM → SUBMITTED/CANCELLED/EXPIRED`。
- 确认前重新查询价格、库存和地址归属。
- `Idempotency-Key` 和订单表唯一约束。
- 重复确认、并发确认、库存不足和价格变化测试。
- 确认式下单后再设计支付入口；Agent 永不直接执行扣款。

第二阶段不得与本 MVP 混合提交，避免在工具安全和审计尚未稳定时开放写操作。

## 5. 推荐交付顺序

```text
Task 1 基线和契约
  ↓
Task 2 agent-service 空壳
  ↓
Task 3 Feign 只读契约
  ↓
Task 4 工具注册和执行器
  ↓
Task 5 模型和 Agent 主循环
  ↓
Task 6 Redis 会话和审计
  ↓
Task 7 网关安全和监控
  ↓
Task 8 评测、回归和交付
  ↓
第二阶段另行评审确认式下单
```

本计划的当前成熟度为 8/10：边界、类结构、接口和验收路径已经明确；剩余不确定性只集中在最终模型供应商和部署环境，二者通过 `ChatModel` 适配器和配置隔离，不影响 MVP 的业务边界。
