package com.hmall.api.security;

import com.hmall.api.dto.OrderDetailDTO;
import com.hmall.api.dto.OrderSubmissionCommand;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 确认式订单命令摘要测试。
 *
 * <p>摘要同时被 agent-service 和 order-service 使用，是“同幂等键重放返回
 * 原订单、改内容判定冲突”的基石。这里验证摘要的稳定性、明细排序无关性
 * 和字段敏感性，任何字段变化都必须产生不同摘要。</p>
 */
class OrderSubmissionHashTest {

    @Test
    void sameCommandProducesStableHash() {
        assertThat(OrderSubmissionHash.of(command()))
                .isEqualTo(OrderSubmissionHash.of(command()))
                .matches("[0-9a-f]{64}");
    }

    @Test
    void detailOrderDoesNotChangeHash() {
        OrderSubmissionCommand command = command();
        command.setDetails(Arrays.asList(
                new OrderDetailDTO().setItemId(7L).setNum(2),
                new OrderDetailDTO().setItemId(3L).setNum(1),
                new OrderDetailDTO().setItemId(9L).setNum(5)));

        OrderSubmissionCommand reordered = command();
        reordered.setDetails(Arrays.asList(
                new OrderDetailDTO().setItemId(9L).setNum(5),
                new OrderDetailDTO().setItemId(7L).setNum(2),
                new OrderDetailDTO().setItemId(3L).setNum(1)));

        assertThat(OrderSubmissionHash.of(command))
                .isEqualTo(OrderSubmissionHash.of(reordered));
    }

    @Test
    void anyCoreFieldChangeProducesDifferentHash() {
        assertHashDiffersWhen(changed -> changed.setUserId(2L));
        assertHashDiffersWhen(changed -> changed.setDraftId("d_other"));
        assertHashDiffersWhen(changed -> changed.setAddressId(99L));
        assertHashDiffersWhen(changed -> changed.setPaymentType(1));
        assertHashDiffersWhen(changed -> changed.setDetails(List.of(
                new OrderDetailDTO().setItemId(7L).setNum(3))));
        assertHashDiffersWhen(changed -> changed.getDetails().get(0).setItemId(8L));
    }

    @Test
    void idempotencyKeyChangeDoesNotAffectContentHash() {
        // 幂等键是"请求标识"，摘要只保护请求内容（用户/草稿/地址/支付类型/
        // 明细）。同一内容换键重放时摘要必须保持不变，否则会被误判为
        // IDEMPOTENCY_CONFLICT；两个服务同时依赖该契约。
        OrderSubmissionCommand original = command();
        OrderSubmissionCommand changedKey = command();
        changedKey.setIdempotencyKey("another-key-123456");

        assertThat(OrderSubmissionHash.of(changedKey))
                .isEqualTo(OrderSubmissionHash.of(original));
    }

    @Test
    void incompleteCommandIsRejected() {
        assertThatThrownBy(() -> OrderSubmissionHash.of(null))
                .isInstanceOf(IllegalArgumentException.class);

        OrderSubmissionCommand noUser = command();
        noUser.setUserId(null);
        assertThatThrownBy(() -> OrderSubmissionHash.of(noUser))
                .isInstanceOf(IllegalArgumentException.class);

        OrderSubmissionCommand noDetails = command();
        noDetails.setDetails(null);
        assertThatThrownBy(() -> OrderSubmissionHash.of(noDetails))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertHashDiffersWhen(java.util.function.Consumer<OrderSubmissionCommand> mutation) {
        OrderSubmissionCommand original = command();
        OrderSubmissionCommand changed = command();
        mutation.accept(changed);
        assertThat(OrderSubmissionHash.of(changed))
                .as("修改后的摘要必须不同于原始摘要")
                .isNotEqualTo(OrderSubmissionHash.of(original));
    }

    private OrderSubmissionCommand command() {
        OrderSubmissionCommand command = new OrderSubmissionCommand();
        command.setUserId(1L);
        command.setDraftId("d_abc123");
        command.setIdempotencyKey("client-key-12345678");
        command.setAddressId(5L);
        command.setPaymentType(2);
        command.setDetails(List.of(new OrderDetailDTO().setItemId(7L).setNum(2)));
        return command;
    }
}
