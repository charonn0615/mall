package com.hmall.api.config;

import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClient;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients;
import org.springframework.context.annotation.Configuration;

/**
 * ClassName: LoadBalancerAutoConfig
 * Package: com.hmall.api.config
 * Description:
 *
 * @Author charon
 * @Create 2026/4/28 18:01
 * @Version 1.0
 */
@Configuration
@LoadBalancerClients(defaultConfiguration = OpenFeignConfig.class)
public class LoadBalancerAutoConfig {
}
