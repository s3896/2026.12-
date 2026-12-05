package com.example.orderservice.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 订单服务接收商品详情接口响应的 DTO，记录查询时的商品名称、单价和可售件数。
 * 首次下单时，订单服务读取其中的名称和单价来计算金额并保存订单。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductSnapshot(
        String productId,
        String name,
//        商品的单价
        Long priceCents,
//        查询到的这一刻可卖数量
        Integer availableStock
) {}
