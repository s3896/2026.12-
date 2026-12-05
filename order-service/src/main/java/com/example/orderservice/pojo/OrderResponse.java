package com.example.orderservice.pojo;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 返回给前端的订单 DTO。下单、订单详情和分页列表共用这套订单字段。
 * from 方法从 Order 实体提取对外字段，并把数据库里的 UTC 时间转成 Instant。
 */
public record OrderResponse(
        String orderId,
        String productId,
        String productName,
        Integer quantity,
        Long amountCents,
        String status,
        Instant createdAt,
        Instant expiresAt,
        String cancelReason,
        int itemCount,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<OrderLine> items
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
                order.getCancelReason(),
                order.getItemCount(),
                order.getItems()
        );
    }
}
