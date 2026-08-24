package com.hmall.agent.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 服务侧 429 和并发保护测试。
 *
 * <p>使用 Spring Mock 请求，不启动 HTTP 服务器，也不连接 Redis。测试
 * 只验证限流边界是否稳定：同一用户/IP 超过分钟额度返回 Retry-After，
 * 请求完成后并发计数释放；这不改变网关的 JWT 行为。</p>
 */
class AgentRateLimitConfigTest {

    @AfterEach
    void clearUserContext() {
        com.hmall.common.utils.UserContext.removeUser();
    }

    @Test
    void returns429AndRetryAfterWhenUserOrIpExceedsMinuteLimit() throws Exception {
        AgentProperties properties = new AgentProperties();
        properties.setRateLimitPerMinute(1);
        properties.setMaxConcurrentSessions(4);
        AgentRateLimitConfig.AgentRateLimitInterceptor interceptor =
                new AgentRateLimitConfig.AgentRateLimitInterceptor(properties);

        MockHttpServletRequest first = request("42", "10.0.0.1");
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(first, firstResponse, new Object())).isTrue();
        interceptor.afterCompletion(first, firstResponse, new Object(), null);

        MockHttpServletRequest second = request("42", "10.0.0.1");
        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(second, secondResponse, new Object())).isFalse();
        assertThat(secondResponse.getStatus()).isEqualTo(429);
        assertThat(secondResponse.getHeader("Retry-After")).isEqualTo("60");
        assertThat(secondResponse.getContentAsString()).contains("AGENT_RATE_LIMITED");
    }

    @Test
    void releasesConcurrentSlotAfterRequestCompletion() throws Exception {
        AgentProperties properties = new AgentProperties();
        properties.setRateLimitPerMinute(10);
        properties.setMaxConcurrentSessions(1);
        AgentRateLimitConfig.AgentRateLimitInterceptor interceptor =
                new AgentRateLimitConfig.AgentRateLimitInterceptor(properties);

        MockHttpServletRequest first = request("42", "10.0.0.2");
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(first, firstResponse, new Object())).isTrue();

        MockHttpServletRequest concurrent = request("42", "10.0.0.2");
        MockHttpServletResponse concurrentResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(concurrent, concurrentResponse, new Object())).isFalse();
        assertThat(concurrentResponse.getStatus()).isEqualTo(429);
        assertThat(concurrentResponse.getContentAsString()).contains("AGENT_CONCURRENCY_LIMITED");

        interceptor.afterCompletion(first, firstResponse, new Object(), null);
        MockHttpServletRequest afterCompletion = request("42", "10.0.0.2");
        MockHttpServletResponse afterCompletionResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(afterCompletion, afterCompletionResponse, new Object()))
                .isTrue();
        interceptor.afterCompletion(afterCompletion, afterCompletionResponse, new Object(), null);
    }

    private MockHttpServletRequest request(String userId, String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/agent/chat");
        request.addHeader("user-info", userId);
        request.setRemoteAddr(ip);
        return request;
    }
}
