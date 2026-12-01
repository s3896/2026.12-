package com.example.orderservice.pojo;

import java.time.Instant;
import java.time.ZoneOffset;

public record OrderResponse(
        String orderId,
        String productId,
        String productName,
        Integer quantity,
        Long amountCents,
        String status,
        Instant createdAt,
        Instant expiresAt,
        String cancelReason
) {
//    把查到的 Order 转成接口要返回的 OrderResponse
    public static OrderResponse from(Order order) {
        Instant expiresAt = order.getExpiresAt() == null
                ? null
                : order.getExpiresAt().toInstant(ZoneOffset.UTC);

        return new OrderResponse(
                order.getOrderId(),
                order.getProductId(),
                order.getProductName(),
                order.getQuantity(),
                order.getAmountCents(),
                order.getStatus(),
                order.getCreatedAt().toInstant(ZoneOffset.UTC),
                expiresAt,
                order.getCancelReason()
        );
    }
}