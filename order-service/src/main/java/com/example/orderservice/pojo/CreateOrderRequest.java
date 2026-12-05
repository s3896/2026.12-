package com.example.orderservice.pojo;

import com.fasterxml.jackson.annotation.JsonCreator;
import tools.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/**
 * 下单请求 DTO，接收 POST /api/orders 请求体中的商品编号和购买件数。
 * 买家 ID 和幂等键由 Controller 从请求头单独读取。
 */
public record CreateOrderRequest(List<Line> items) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static CreateOrderRequest fromJson(JsonNode body) {
        if (body.has("items")) {
            if (!body.path("items").isArray() || body.has("productId") || body.has("quantity")
                    || body.path("items").size() < 1 || body.path("items").size() > 10) {
                throw new IllegalArgumentException("购物车下单需要 1 至 10 个商品，不能同时提交单商品字段");
            }
            var items = new ArrayList<Line>();
            for (JsonNode item : body.path("items")) items.add(parseLine(item));
            return new CreateOrderRequest(List.copyOf(items));
        }
        return new CreateOrderRequest(List.of(parseLine(body)));
    }

    private static Line parseLine(JsonNode item) {
        JsonNode productId = item.path("productId");
        JsonNode quantity = item.path("quantity");
        if (!productId.isString() || !quantity.isIntegralNumber() || !quantity.canConvertToInt()) {
            throw new IllegalArgumentException("商品编号须为字符串，件数须为 32 位整数");
        }
        return new Line(productId.stringValue(), quantity.intValue());
    }

    public record Line(String productId, int quantity) {}
}
