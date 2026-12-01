package com.example.inventoryservice.pojo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@AllArgsConstructor
@NoArgsConstructor
@Data
public class Product {
    private String productId;
    private String name;
//    商品当前价格
    private Long priceCents;
//    商品当前可售数量
    private Integer availableStock;
}
