package com.hmall.agent.controller;

import com.hmall.agent.api.dto.OrderDraftConfirmRequest;
import com.hmall.agent.api.dto.OrderDraftConfirmResponse;
import com.hmall.agent.api.dto.OrderDraftCreateRequest;
import com.hmall.agent.api.dto.OrderDraftResponse;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.orderdraft.DraftPricingSnapshot;
import com.hmall.agent.orderdraft.OrderDraft;
import com.hmall.agent.orderdraft.OrderDraftException;
import com.hmall.agent.orderdraft.OrderDraftService;
import com.hmall.agent.orderdraft.OrderSnapshotService;
import com.hmall.api.client.OrderClient;
import com.hmall.api.dto.OrderDetailDTO;
import com.hmall.api.dto.OrderSubmissionCommand;
import com.hmall.api.dto.OrderSubmissionResult;
import com.hmall.api.security.OrderSubmissionHash;
import com.hmall.common.utils.UserContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 订单草稿和显式确认的 HTTP 入口。
 *
 * <p>这里故意没有把确认动作注册到 AgentOrchestrator 的工具白名单中。
 * 模型只能在对话中展示草稿并提示用户确认；真正的写请求必须由已登录
 * 用户独立调用本 Controller，并且确认正文和 Idempotency-Key 都要通过校验。</p>
 */
@Validated
@RestController
@RequestMapping("/agent/order-drafts")
public class AgentOrderDraftController {

    private final AgentProperties properties;
    private final OrderDraftService draftService;
    private final OrderSnapshotService snapshotService;
    private final OrderClient orderClient;

    public AgentOrderDraftController(AgentProperties properties,
                                     OrderDraftService draftService,
                                     OrderSnapshotService snapshotService,
                                     OrderClient orderClient) {
        this.properties = properties;
        this.draftService = draftService;
        this.snapshotService = snapshotService;
        this.orderClient = orderClient;
    }

    /** 创建 Redis 草稿；此时还没有订单写入、扣款或支付状态变化。 */
    @PostMapping
    public ResponseEntity<OrderDraftResponse> create(
            @Valid @RequestBody OrderDraftCreateRequest request,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        ensureEnabled();
        Long userId = requireUserId();
        String actualTraceId = traceIdOrCreate(traceId);

        DraftPricingSnapshot snapshot = snapshotService.buildCartSnapshot(
                userId, request.getItemIds(), request.getAddressId());
        OrderDraft draft = draftService.create(userId, request.getConversationId(),
                request.getSource(), snapshot, request.getPaymentType());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(OrderDraftResponse.fromDraft(draft, actualTraceId));
    }

    /** 只读取当前用户的草稿，不接受请求体中的 userId。 */
    @GetMapping("/{draftId}")
    public ResponseEntity<OrderDraftResponse> get(
            @PathVariable("draftId") String draftId,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        ensureEnabled();
        Long userId = requireUserId();
        OrderDraft draft = draftService.get(userId, draftId);
        return ResponseEntity.ok(OrderDraftResponse.fromDraft(draft, traceIdOrCreate(traceId)));
    }

    /**
     * 处理用户的独立确认动作。
     *
     * <p>顺序固定为：确认文本校验 → 草稿租约 → 重新读取购物车/商品/地址 →
     * 比较完整快照 → 生成服务端摘要 → 调用订单服务 → 标记草稿 SUBMITTED。
     * 任意重核价失败都会在调用订单服务之前结束，订单服务返回成功后才修改
     * 草稿状态；重复请求由 order-service 的数据库幂等记录返回原订单。</p>
     */
    @PostMapping("/{draftId}/confirm")
    public ResponseEntity<OrderDraftConfirmResponse> confirm(
            @PathVariable("draftId") String draftId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId,
            @Valid @RequestBody OrderDraftConfirmRequest request) {
        ensureEnabled();
        Long userId = requireUserId();
        if (request == null || !"CONFIRM".equals(request.getConfirmation())) {
            throw new OrderDraftException("CONFIRMATION_REQUIRED", "必须提交明确的 CONFIRM 确认");
        }

        String actualTraceId = traceIdOrCreate(traceId);
        String normalizedIdempotencyKey = normalizeIdempotencyKey(idempotencyKey);
        OrderDraftService.ConfirmationLease lease =
                draftService.acquireConfirmationLease(userId, draftId);
        try {
            OrderDraft draft = draftService.get(userId, draftId);
            List<Long> itemIds = draft.getPricingSnapshot().getItems().stream()
                    .map(DraftPricingSnapshot.ItemSnapshot::getItemId)
                    .collect(Collectors.toList());
            Long addressId = draft.getPricingSnapshot().getAddress().getAddressId();

            // 草稿创建与确认之间可能发生改价、下架、库存变化或地址变化，必须完整重查。
            DraftPricingSnapshot currentSnapshot = snapshotService.buildCartSnapshot(
                    userId, itemIds, addressId);
            draftService.ensureSnapshotUnchanged(draft, currentSnapshot);

            OrderSubmissionCommand command = buildSubmissionCommand(
                    userId, draft, currentSnapshot, normalizedIdempotencyKey);
            OrderSubmissionResult submission;
            try {
                submission = orderClient.submitConfirmedOrder(normalizedIdempotencyKey, command);
            } catch (RuntimeException ex) {
                // 不把 Feign URL 或下游堆栈返回给客户端；幂等键允许用户安全重试。
                throw new OrderDraftException("ORDER_CREATE_FAILED", "订单服务暂时不可用", ex);
            }
            if (submission == null || submission.getOrderId() == null
                    || !"SUBMITTED".equals(submission.getStatus())
                    || !"UNPAID".equals(submission.getPaymentStatus())) {
                throw new OrderDraftException("ORDER_CREATE_FAILED", "订单服务返回结果无效");
            }

            OrderDraft submitted = draftService.markSubmitted(lease);
            OrderDraftConfirmResponse response = new OrderDraftConfirmResponse();
            response.setDraftId(submitted.getDraftId());
            response.setStatus("SUBMITTED");
            response.setOrderId(submission.getOrderId());
            response.setPaymentStatus("UNPAID");
            response.setTraceId(actualTraceId);
            return ResponseEntity.ok(response);
        } finally {
            // 令牌只在服务端内存和 Redis Lua 脚本之间传递，永远不进入响应或日志。
            draftService.releaseConfirmationLease(userId, draftId, lease.getToken());
        }
    }

    /**
     * 取消尚未提交的草稿。
     *
     * <p>这里仅修改 Agent Redis 草稿，不调用订单取消、库存恢复或支付退款接口。
     * 已经 SUBMITTED 的订单不属于草稿取消范围。</p>
     */
    @PostMapping("/{draftId}/cancel")
    public ResponseEntity<OrderDraftResponse> cancel(
            @PathVariable("draftId") String draftId,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        ensureEnabled();
        Long userId = requireUserId();
        OrderDraft draft = draftService.cancel(userId, draftId);
        return ResponseEntity.ok(OrderDraftResponse.fromDraft(draft, traceIdOrCreate(traceId)));
    }

    /** 将草稿快照转换成订单服务命令，价格和总金额不会进入命令。 */
    private OrderSubmissionCommand buildSubmissionCommand(
            Long userId, OrderDraft draft, DraftPricingSnapshot snapshot,
            String idempotencyKey) {
        OrderSubmissionCommand command = new OrderSubmissionCommand();
        command.setUserId(userId);
        command.setDraftId(draft.getDraftId());
        command.setIdempotencyKey(normalizeIdempotencyKey(idempotencyKey));
        command.setAddressId(snapshot.getAddress().getAddressId());
        command.setPaymentType(draft.getPaymentType());

        List<OrderDetailDTO> details = new ArrayList<>();
        for (DraftPricingSnapshot.ItemSnapshot item : snapshot.getItems()) {
            OrderDetailDTO detail = new OrderDetailDTO();
            detail.setItemId(item.getItemId());
            detail.setNum(item.getQuantity());
            details.add(detail);
        }
        command.setDetails(details);
        // order-service 会使用同一个公共算法重算摘要，确保 Agent 不能伪造明细。
        command.setRequestHash(OrderSubmissionHash.of(command));
        return command;
    }

    private String normalizeIdempotencyKey(String value) {
        if (value == null) {
            throw new OrderDraftException("IDEMPOTENCY_CONFLICT", "缺少 Idempotency-Key");
        }
        String normalized = value.trim();
        if (normalized.length() < 8 || normalized.length() > 128
                || !normalized.matches("[A-Za-z0-9._:-]+")) {
            throw new OrderDraftException("IDEMPOTENCY_CONFLICT", "Idempotency-Key 无效");
        }
        return normalized;
    }

    private Long requireUserId() {
        Long userId = UserContext.getUser();
        if (userId == null || userId <= 0) {
            throw new OrderDraftException("DRAFT_FORBIDDEN", "请先登录");
        }
        return userId;
    }

    private String traceIdOrCreate(String traceId) {
        return traceId == null || traceId.trim().isEmpty()
                ? "agent-order-" + UUID.randomUUID() : traceId;
    }

    private void ensureEnabled() {
        if (!properties.isConfirmedOrderEnabled()) {
            throw new OrderDraftException("FEATURE_DISABLED", "确认式下单功能尚未开启");
        }
    }
}
