package com.example.orderservice.pojo;

import java.util.List;

/**
 * 订单分页容器。items 是当前页的记录，page 从 1 开始，size 是每页上限。
 * total 是当前买家的全部订单数。T 可以是查库得到的 Order 或对外返回的 OrderResponse。
 */
public record PageResult<T>(List<T> items, int page, int size, long total) {
}
