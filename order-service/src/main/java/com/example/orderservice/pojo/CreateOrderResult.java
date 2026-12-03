package com.example.orderservice.pojo;

/**
 * Service 交给 Controller 的下单结果。order 是本次要返回的订单。
 * created 为 true 表示新建订单，Controller 返回 201。重试返回已有订单时为 false，返回 200。
 */
public record CreateOrderResult(Order order, boolean created) {

}