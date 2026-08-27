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

    @Test
    void orderDraftFieldsAreSerializedIntoFinalLog() {
        AgentAuditRecord record = AgentAuditRecord.builder()
                .traceId("trace-9")
                .userId(42L)
                .conversationId("c-9")
                .toolName("orderDraft")
                .draftId("d_abc123")
                .statusTransition("WAITING_CONFIRM->SUBMITTED")
                .repricingResult("SUCCESS")
                .idempotencyKeyHash(service.sha256Hex("client-key-12345678"))
                .orderId(100L)
                .success(true)
                .build();

        service.record(record);

        String message = appender.list.get(0).getFormattedMessage();
        assertThat(message)
                .contains("\"draftId\":\"d_abc123\"")
                .contains("\"statusTransition\":\"WAITING_CONFIRM->SUBMITTED\"")
                .contains("\"repricingResult\":\"SUCCESS\"")
                .contains("\"idempotencyKeyHash\":\""
                        + service.sha256Hex("client-key-12345678") + "\"")
                .contains("\"orderId\":100")
                .doesNotContain("client-key-12345678");
    }

    @Test
    void sha256HexIsDeterministicAndNeverRevealsTheOriginalValue() {
        String hash = service.sha256Hex("client-key-12345678");
        assertThat(hash).matches("[0-9a-f]{64}");
        assertThat(service.sha256Hex("client-key-12345678")).isEqualTo(hash);
        assertThat(service.sha256Hex("another-key-123456")).isNotEqualTo(hash);
        assertThat(service.sha256Hex(null)).isNull();
        assertThat(service.sha256Hex("")).isNull();
    }

    @Test
    void hashFieldIsNotMangledByCardNumberPattern() {
        // 以 13 位以上连续数字开头的十六进制摘要不能被银行卡号模式替换，
        // 否则排障时无法按哈希关联同一次确认请求。
        String digitHeavyHash = "1234567890123abcdef0123456789abcdef0123456789abcdef0123456789ab";
        service.record(AgentAuditRecord.builder()
                .traceId("trace-hash")
                .userId(1L)
                .toolName("orderDraft")
                .idempotencyKeyHash(digitHeavyHash)
                .success(true)
                .build());

        String message = appender.list.get(0).getFormattedMessage();
        assertThat(message).contains("\"idempotencyKeyHash\":\"" + digitHeavyHash + "\"");
    }
}
