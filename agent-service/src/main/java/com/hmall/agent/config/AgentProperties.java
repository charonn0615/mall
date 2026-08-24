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
}
