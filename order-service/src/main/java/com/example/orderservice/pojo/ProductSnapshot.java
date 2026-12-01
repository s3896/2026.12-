package com.example.orderservice.pojo;
//商品接口的响应接收类，接收商品服务查询后返回的数据
public record ProductSnapshot(
        String productId,
        String name,
//        商品的单价
        Long priceCents,
//        查询到的这一刻可卖数量
        Integer availableStock
) {}