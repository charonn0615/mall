package com.hmall.agent;

import com.hmall.agent.config.AgentProperties;
import com.hmall.common.advice.CommonExceptionAdvice;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.discovery.register-enabled=false",
        "spring.cloud.nacos.config.enabled=false",
        // 用一个非本机地址验证环境变量占位符确实绑定到了 Redis 客户端属性。
        // 如果配置仍写在 spring.data.redis，这个断言会保持为默认 localhost，能够
        // 在服务启动前捕获“配置看似传入、客户端实际未使用”的问题。
        "AGENT_REDIS_HOST=192.168.100.128",
        "AGENT_REDIS_PORT=6379"
})
@ActiveProfiles("test")
class AgentApplicationTest {

    @Autowired
    private AgentProperties agentProperties;

    @Autowired
    private RedisProperties redisProperties;

    @Autowired
    private CommonExceptionAdvice commonExceptionAdvice;

    @Test
    void contextLoadsWithExternalIntegrationsDisabled() {
        assertThat(agentProperties.getMaxToolRounds()).isEqualTo(6);
        assertThat(agentProperties.getToolTimeoutMs()).isEqualTo(2000);
        assertThat(agentProperties.getConversationTtlSeconds()).isEqualTo(86400);
        assertThat(agentProperties.getMaxMessages()).isEqualTo(20);
        assertThat(agentProperties.getMaxConcurrentSessions()).isEqualTo(4);
    }

    @Test
    void bindsRemoteRedisAddressToSpringBootRedisProperties() {
        // Spring Boot 2.7 的 Redis 自动配置读取 spring.redis.*；这里只验证绑定结果，
        // 不执行 PING，因此该测试不会依赖本机或虚拟机中的 Redis 是否正在运行。
        assertThat(redisProperties.getHost()).isEqualTo("192.168.100.128");
        assertThat(redisProperties.getPort()).isEqualTo(6379);
    }

    @Test
    void importsCommonExceptionAdviceIntoAgentApplicationContext() {
        // 公共异常 advice 位于 com.hmall.common 包下，不在 Agent 默认组件扫描范围内。
        // 显式验证它已进入运行时上下文，避免 FEATURE_DISABLED 等领域异常退化成 500。
        assertThat(commonExceptionAdvice).isNotNull();
    }
}
