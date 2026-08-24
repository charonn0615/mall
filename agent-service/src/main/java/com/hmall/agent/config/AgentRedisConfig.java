package com.hmall.agent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * Agent 专用 Redis 序列化配置。
 *
 * <p>会话内容采用“一个 Key 对应一个 JSON 字符串”的方式保存，而不是
 * 直接使用 JDK 序列化。这样做有三个实际收益：数据可被运维工具读取，
 * 不依赖 Java 类名变化，并且不会因为反序列化外部类型而扩大安全风险。
 * Key 和 Value 都明确使用 UTF-8 字符串序列化，避免默认 JDK 二进制格式
 * 进入共享 Redis。</p>
 */
@Configuration
public class AgentRedisConfig {

    /**
     * 创建只供 Agent 会话使用的模板。
     *
     * <p>通过独立 Bean 名称和统一序列化器，避免误用其他模块可能存在的
     * RedisTemplate 默认配置。会话服务还会在写入时设置 TTL，因此这里
     * 不把过期策略隐藏在序列化配置里。</p>
     */
    @Bean("agentRedisTemplate")
    public RedisTemplate<String, String> agentRedisTemplate(
            RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, String> template = new RedisTemplate<>();
        StringRedisSerializer serializer = new StringRedisSerializer();
        template.setConnectionFactory(connectionFactory);
        template.setKeySerializer(serializer);
        template.setHashKeySerializer(serializer);
        template.setValueSerializer(serializer);
        template.setHashValueSerializer(serializer);
        template.afterPropertiesSet();
        return template;
    }
}
