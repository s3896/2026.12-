package com.example.inventoryservice.pojo;

import lombok.AllArgsConstructor;
import lombok.Data;
import java.util.List;

/**
 * 商品列表接口的分页响应。items 是当前页的结果，page 是页码，
 * size 是每页条数上限，total 是符合查询条件的商品总数。
 *
 * @param <T> 当前页中每一项的数据类型，商品列表中为 Product
 */
@Data
@AllArgsConstructor
public class PageResult<T> {
    private List<T> items;
    private int page;
    private int size;
    private long total;
}