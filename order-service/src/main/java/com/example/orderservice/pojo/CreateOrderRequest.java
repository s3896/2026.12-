package com.example.orderservice.pojo;

import com.fasterxml.jackson.annotation.JsonCreator;
import tools.jackson.databind.JsonNode;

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
