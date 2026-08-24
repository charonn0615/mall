package com.hmall.agent.audit;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 审计脱敏测试。
 *
 * <p>除了验证辅助方法，还挂载 Logback 内存 Appender 检查最终日志文本，
 * 确保真实密码、Token 和银行卡号没有因为调用链变化而出现在日志中。</p>
 */
class AgentAuditServiceTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger("AGENT_AUDIT");
    private ListAppender<ILoggingEvent> appender;
    private AgentAuditService service;

    @BeforeEach
    void setUp() {
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        service = new AgentAuditService(new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
    }

    @Test
    void sensitiveFieldsAndCardNumbersAreRedactedInFinalLog() {
        AgentAuditRecord record = AgentAuditRecord.builder()
                .traceId("trace-1")
                .userId(42L)
                .conversationId("c-1")
                .toolName("queryPayStatus")
                .success(true)
                .parameterSummary("password=secret-password token=secret-token card=6222021234567890")
                .build();

        service.record(record);

        String message = appender.list.get(0).getFormattedMessage();
        assertThat(message).contains("[REDACTED]");
        assertThat(message).doesNotContain("secret-password");
        assertThat(message).doesNotContain("secret-token");
        assertThat(message).doesNotContain("6222021234567890");
    }

    @Test
    void fieldNameRedactionDoesNotReturnOriginalValue() {
        assertThat(service.redactField("apiKey", "sk-secret")).isEqualTo("[REDACTED]");
        assertThat(service.redact("card=6222021234567890")).doesNotContain("6222021234567890");
        assertThat(service.isSensitiveField("Authorization")).isTrue();
    }
}
