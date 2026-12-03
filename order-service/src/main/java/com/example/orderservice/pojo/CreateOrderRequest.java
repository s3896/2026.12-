package com.example.orderservice.pojo;

import com.fasterxml.jackson.annotation.JsonCreator;
import tools.jackson.databind.JsonNode;

/**
 * 下单请求 DTO，接收 POST /api/orders 请求体中的商品编号和购买件数。
 * 买家 ID 和幂等键由 Controller 从请求头单独读取。
 */
public record CreateOrderRequest(
        String productId,
        Integer quantity
) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static CreateOrderRequest fromJson(JsonNode body) {
        JsonNode productId = body.path("productId");
        JsonNode quantity = body.path("quantity");
        if (!productId.isString() || !quantity.isIntegralNumber() || !quantity.canConvertToInt()) {
            throw new IllegalArgumentException("商品编号须为字符串，件数须为 32 位整数");
        }
        return new CreateOrderRequest(productId.stringValue(), quantity.intValue());
    }
}
