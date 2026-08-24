package com.hmall.agent;

import com.hmall.agent.config.AgentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.discovery.register-enabled=false",
        "spring.cloud.nacos.config.enabled=false"
})
@ActiveProfiles("test")
class AgentApplicationTest {

    @Autowired
    private AgentProperties agentProperties;

    @Test
    void contextLoadsWithExternalIntegrationsDisabled() {
        assertThat(agentProperties.getMaxToolRounds()).isEqualTo(6);
        assertThat(agentProperties.getToolTimeoutMs()).isEqualTo(2000);
        assertThat(agentProperties.getConversationTtlSeconds()).isEqualTo(86400);
        assertThat(agentProperties.getMaxMessages()).isEqualTo(20);
        assertThat(agentProperties.getMaxConcurrentSessions()).isEqualTo(4);
    }
}
