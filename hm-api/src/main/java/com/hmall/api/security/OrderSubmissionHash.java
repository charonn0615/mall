package com.hmall.api.security;

import com.hmall.api.dto.OrderDetailDTO;
import com.hmall.api.dto.OrderSubmissionCommand;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 计算确认式订单命令的稳定摘要。
 *
 * <p>幂等键只能回答“是不是同一个请求标识”，不能证明请求内容没有被
 * 改写。因此 order-service 会使用本类根据用户、草稿、地址、支付类型和
 * 商品明细重新计算摘要，再与命令中的 requestHash 比较。商品明细先按
 * itemId 排序，避免 JSON/List 顺序差异造成同一业务请求被误判为冲突。</p>
 *
 * <p>该摘要不包含价格、库存或总金额，因为这些数据必须由 order-service
 * 在事务中重新查询和计算；把客户端金额放进摘要不会让它变得可信。</p>
 */
public final class OrderSubmissionHash {

    private OrderSubmissionHash() {
        // 纯函数工具类不保存状态，不允许实例化。
    }

    /** 生成 64 位小写 SHA-256 摘要，供 Agent 和 order-service 共同使用。 */
    public static String of(OrderSubmissionCommand command) {
        if (command == null || command.getUserId() == null || command.getDraftId() == null
                || command.getAddressId() == null || command.getPaymentType() == null
                || command.getDetails() == null) {
            throw new IllegalArgumentException("订单提交命令字段不完整");
        }

        List<OrderDetailDTO> details = new ArrayList<>(command.getDetails());
        details.sort(Comparator.comparing(OrderDetailDTO::getItemId,
                Comparator.nullsFirst(Long::compareTo)));

        StringBuilder canonical = new StringBuilder();
        canonical.append(command.getUserId()).append('|')
                .append(command.getDraftId()).append('|')
                .append(command.getAddressId()).append('|')
                .append(command.getPaymentType());
        for (OrderDetailDTO detail : details) {
            canonical.append('|').append(detail == null ? "null" : detail.getItemId())
                    .append(':').append(detail == null ? "null" : detail.getNum());
        }

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 是 Java 标准实现必须提供的算法，缺失代表运行环境不可用。
            throw new IllegalStateException("JDK 不支持 SHA-256", ex);
        }
    }
}
