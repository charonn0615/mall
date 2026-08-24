package com.hmall.agent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    /** 模型兼容接口的基础地址，只能从环境变量或 Nacos 注入。 */
    private String modelBaseUrl;

    /**
     * 模型 API Key。代码不提供默认值，也不应在日志、异常或审计摘要中出现。
     */
    private String modelApiKey;

    /** 供应商侧模型名称，用于请求体和审计维度，不保存任何密钥信息。 */
    private String modelName;

    /** 一次用户请求允许的最大工具编排轮数，防止模型无限规划。 */
    private int maxToolRounds = 6;

    /** 单个工具调用的硬超时，单位毫秒；超时后返回 TOOL_TIMEOUT。 */
    private int toolTimeoutMs = 2000;

    /** 会话最后一次成功保存后的存活时间，单位秒，默认 24 小时。 */
    private int conversationTtlSeconds = 86400;

    /** Redis 会话最多保留的消息数，存储层按尾部裁剪而不是无限追加。 */
    private int maxMessages = 20;

    /** 每个用户的分钟级请求上限，Task 7 的限流配置会复用该值。 */
    private int rateLimitPerMinute = 60;

    /** 单个 Agent 实例允许的同时处理会话数，超过后返回 HTTP 429。 */
    private int maxConcurrentSessions = 4;

    /**
     * 订单草稿的 Redis 存活时间，单位秒，默认 30 分钟。
     *
     * <p>草稿不是订单本身，只是一次短暂的核价快照，因此不能沿用会话的
     * 24 小时 TTL。这个值过短会让用户还没确认草稿就失效，过长则会让
     * 价格、库存和地址快照长期占用 Redis，并增加用户误确认旧价格的风险。
     * OrderDraftService 启动时会再次校验它必须处于 60 秒到 2 小时之间。</p>
     */
    private int orderDraftTtlSeconds = 1800;

    /** 单个订单草稿最多保存的商品种类数，防止一次请求写入过大的 Redis 文档。 */
    private int orderDraftMaxItems = 50;

    /** 单个商品允许购买的最大数量；最终业务上限仍由订单服务再次校验。 */
    private int orderDraftMaxQuantity = 99;

    /**
     * 确认流程的 Redis 互斥锁租约时间，单位秒。
     *
     * <p>确认过程中需要调用商品、用户和订单服务，不能只依赖 Java
     * synchronized。这个租约用于避免同一草稿的两个确认请求并发通过；
     * 订单服务的数据库唯一幂等约束仍是最终防线，而不是把 Redis 锁当成
     * 唯一的幂等机制。</p>
     */
    private int orderDraftConfirmationLockSeconds = 120;

    /**
     * 第二阶段确认式下单总开关，默认关闭。
     *
     * <p>即使相关 Controller 已经部署，开关关闭时也不能触发订单写接口，
     * 便于先部署代码、完成只读回归，再按小流量逐步放开。</p>
     */
    private boolean confirmedOrderEnabled;

    public String getModelBaseUrl() {
        return modelBaseUrl;
    }

    public void setModelBaseUrl(String modelBaseUrl) {
        this.modelBaseUrl = modelBaseUrl;
    }

    public String getModelApiKey() {
        return modelApiKey;
    }

    public void setModelApiKey(String modelApiKey) {
        this.modelApiKey = modelApiKey;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public int getMaxToolRounds() {
        return maxToolRounds;
    }

    public void setMaxToolRounds(int maxToolRounds) {
        this.maxToolRounds = maxToolRounds;
    }

    public int getToolTimeoutMs() {
        return toolTimeoutMs;
    }

    public void setToolTimeoutMs(int toolTimeoutMs) {
        this.toolTimeoutMs = toolTimeoutMs;
    }

    public int getConversationTtlSeconds() {
        return conversationTtlSeconds;
    }

    public void setConversationTtlSeconds(int conversationTtlSeconds) {
        this.conversationTtlSeconds = conversationTtlSeconds;
    }

    public int getMaxMessages() {
        return maxMessages;
    }

    public void setMaxMessages(int maxMessages) {
        this.maxMessages = maxMessages;
    }

    public int getRateLimitPerMinute() {
        return rateLimitPerMinute;
    }

    public void setRateLimitPerMinute(int rateLimitPerMinute) {
        this.rateLimitPerMinute = rateLimitPerMinute;
    }

    public int getMaxConcurrentSessions() {
        return maxConcurrentSessions;
    }

    public void setMaxConcurrentSessions(int maxConcurrentSessions) {
        this.maxConcurrentSessions = maxConcurrentSessions;
    }

    public int getOrderDraftTtlSeconds() {
        return orderDraftTtlSeconds;
    }

    public void setOrderDraftTtlSeconds(int orderDraftTtlSeconds) {
        this.orderDraftTtlSeconds = orderDraftTtlSeconds;
    }

    public int getOrderDraftMaxItems() {
        return orderDraftMaxItems;
    }

    public void setOrderDraftMaxItems(int orderDraftMaxItems) {
        this.orderDraftMaxItems = orderDraftMaxItems;
    }

    public int getOrderDraftMaxQuantity() {
        return orderDraftMaxQuantity;
    }

    public void setOrderDraftMaxQuantity(int orderDraftMaxQuantity) {
        this.orderDraftMaxQuantity = orderDraftMaxQuantity;
    }

    public int getOrderDraftConfirmationLockSeconds() {
        return orderDraftConfirmationLockSeconds;
    }

    public void setOrderDraftConfirmationLockSeconds(int orderDraftConfirmationLockSeconds) {
        this.orderDraftConfirmationLockSeconds = orderDraftConfirmationLockSeconds;
    }

    public boolean isConfirmedOrderEnabled() {
        return confirmedOrderEnabled;
    }

    public void setConfirmedOrderEnabled(boolean confirmedOrderEnabled) {
        this.confirmedOrderEnabled = confirmedOrderEnabled;
    }
}
