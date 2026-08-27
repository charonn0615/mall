package com.hmall.agent;

import com.hmall.api.config.DefaultFeignConfig;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.EnableFeignClients;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class AgentApplicationFeignConfigTest {

    @Test
    void enablesDefaultFeignConfigForUserInfoPropagation() {
        EnableFeignClients annotation = AgentApplication.class.getAnnotation(EnableFeignClients.class);

        assertThat(annotation).isNotNull();
        assertThat(Arrays.asList(annotation.defaultConfiguration()))
                .contains(DefaultFeignConfig.class);
    }
}
