package com.example.inventoryservice.pojo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 商品数据对象。MyBatis 将 products 表的一行映射为 Product，
 * 商品列表和详情接口也用它返回商品编号、名称、当前单价和可售库存。
 */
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
    private String description;
    private String imageKey;
    private String status;
    private Integer revision;
    @JsonIgnore
    private String lastChangeId;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String cloudSyncStatus;
}
