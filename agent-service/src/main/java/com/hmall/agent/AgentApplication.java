package com.hmall.agent;

import com.hmall.api.config.DefaultFeignConfig;
import com.hmall.agent.config.AgentProperties;
import com.hmall.common.advice.CommonExceptionAdvice;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import org.springframework.cloud.openfeign.EnableFeignClients;

@SpringBootApplication
@EnableFeignClients(basePackages = "com.hmall.api", defaultConfiguration = DefaultFeignConfig.class)
@EnableConfigurationProperties(AgentProperties.class)
@Import(CommonExceptionAdvice.class)
public class AgentApplication {

    /**
     * Agent 服务的启动入口。
     *
     * <p>这里显式导入公共异常处理器，而不是扩大 {@code @SpringBootApplication}
     * 的组件扫描范围。Agent 默认只扫描 {@code com.hmall.agent}，公共模块位于
     * {@code com.hmall.common}，如果不显式导入，Controller 抛出的
     * {@code CommonException} 就会落入 Spring Boot 默认的 500 响应，导致诸如
     * “功能开关关闭”这类可预期业务结果无法返回稳定的 503 和错误码。</p>
     *
     * <p>采用 {@code @Import} 还可以避免把公共模块中的其他组件全部纳入 Agent
     * 的扫描范围，减少跨模块隐式装配，保持本服务的启动边界清晰。</p>
     */

    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }
}
