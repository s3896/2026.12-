package com.example.orderservice.pojo;

/** 多商品订单中的价格快照。库存和金额都按这份不可变明细处理。 */
public record OrderLine(String productId, String productName, long unitPriceCents, int quantity) {}
