package com.hmall.agent.config;

import com.hmall.common.utils.UserContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Agent 服务侧的轻量限流配置。
 *
 * <p>网关负责统一入口和 JWT 校验，服务自身仍需要最后一道限流边界，
 * 防止绕过网关直连 8087 或某个网关实例配置失效。MVP 使用进程内滑动
 * 时间窗和并发计数，不新增数据库或业务表；生产多实例部署时应在网关
 * 或共享 Redis 层再配置全局限流，本文档会明确这一点。</p>
 */
@Configuration
public class AgentRateLimitConfig implements WebMvcConfigurer {

    private final AgentRateLimitInterceptor interceptor;

    public AgentRateLimitConfig(AgentProperties properties) {
        this.interceptor = new AgentRateLimitInterceptor(properties);
    }

    /** 暴露拦截器 Bean，便于测试和后续 Micrometer 指标绑定复用同一个实例。 */
    @Bean
    public HandlerInterceptor agentRateLimitInterceptor() {
        return interceptor;
    }

    /** 只拦截 Agent API，不影响商品、订单等现有微服务接口。 */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/agent/**");
    }

    /**
     * 实际限流实现：用户 ID 和客户端 IP 分别拥有分钟窗口，同时限制并发会话。
     *
     * <p>用户 ID 优先从已建立的 UserContext 读取，缺失时才读取网关注入的
     * user-info 头用于限流分桶。这个头不参与授权判断，授权仍由 AgentController
     * 的 UserContext 检查完成。IP 只用于控制资源消耗，不作为用户身份来源。</p>
     */
    static final class AgentRateLimitInterceptor implements HandlerInterceptor {
        private static final String CONCURRENCY_ATTRIBUTE =
                AgentRateLimitInterceptor.class.getName() + ".CONCURRENCY_KEY";

        private final AgentProperties properties;
        private final ConcurrentMap<String, WindowCounter> windows = new ConcurrentHashMap<>();
        private final ConcurrentMap<String, AtomicInteger> concurrentSessions = new ConcurrentHashMap<>();

        AgentRateLimitInterceptor(AgentProperties properties) {
            this.properties = properties;
        }

        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                                 Object handler) throws IOException {
            String userKey = userKey(request);
            String ipKey = "ip:" + safeIp(request.getRemoteAddr());
            int limit = Math.max(1, properties.getRateLimitPerMinute());

            // 同时检查用户和 IP，避免单个账号或单个来源消耗整个实例的模型配额。
            if (!allow(windows.computeIfAbsent(userKey, ignored -> new WindowCounter()), limit)
                    || !allow(windows.computeIfAbsent(ipKey, ignored -> new WindowCounter()), limit)) {
                reject(response, "AGENT_RATE_LIMITED", "请求过于频繁，请稍后重试");
                return false;
            }

            int maxConcurrent = Math.max(1, properties.getMaxConcurrentSessions());
            AtomicInteger active = concurrentSessions.computeIfAbsent(userKey,
                    ignored -> new AtomicInteger());
            if (active.incrementAndGet() > maxConcurrent) {
                active.decrementAndGet();
                reject(response, "AGENT_CONCURRENCY_LIMITED", "并发会话数已达到上限");
                return false;
            }
            request.setAttribute(CONCURRENCY_ATTRIBUTE, userKey);
            return true;
        }

        @Override
        public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                    Object handler, Exception ex) {
            Object value = request.getAttribute(CONCURRENCY_ATTRIBUTE);
            if (value == null) {
                return;
            }
            String key = String.valueOf(value);
            AtomicInteger active = concurrentSessions.get(key);
            if (active != null && active.decrementAndGet() <= 0) {
                // 只清理已经归零的桶，防止无界保留历史用户的并发计数对象。
                concurrentSessions.remove(key, active);
            }
        }

        private boolean allow(WindowCounter counter, int limit) {
            return counter.tryAcquire(limit, System.currentTimeMillis());
        }

        private String userKey(HttpServletRequest request) {
            Long userId = UserContext.getUser();
            if (userId == null) {
                userId = parseHeaderUserId(request.getHeader("user-info"));
            }
            return userId == null ? "anonymous" : "user:" + userId;
        }

        private Long parseHeaderUserId(String value) {
            try {
                return value == null || value.trim().isEmpty() ? null : Long.valueOf(value);
            } catch (NumberFormatException ex) {
                // 非法头只影响限流分桶，不能把异常或伪造身份传给业务层。
                return null;
            }
        }

        private String safeIp(String remoteAddr) {
            return remoteAddr == null || remoteAddr.trim().isEmpty() ? "unknown" : remoteAddr;
        }

        private void reject(HttpServletResponse response, String errorCode, String message)
                throws IOException {
            // javax.servlet 4.0 的常量集合不保证包含 429，直接使用标准 HTTP 状态码更兼容。
            response.setStatus(429);
            response.setHeader("Retry-After", "60");
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"errorCode\":\"" + errorCode
                    + "\",\"message\":\"" + message + "\"}");
        }
    }

    /**
     * 一个用户/IP 在当前分钟内的计数器。
     *
     * <p>方法使用 synchronized 保证窗口切换和计数递增原子化；临界区只
     * 包含两个 long 操作，避免把模型调用放进锁中。窗口过期后重新开始，
     * 这比固定周期定时任务更容易在服务重启时自然恢复。</p>
     */
    static final class WindowCounter {
        private long windowStart = System.currentTimeMillis();
        private int count;

        synchronized boolean tryAcquire(int limit, long now) {
            if (now - windowStart >= 60_000L) {
                windowStart = now;
                count = 0;
            }
            if (count >= limit) {
                return false;
            }
            count++;
            return true;
        }
    }
}
