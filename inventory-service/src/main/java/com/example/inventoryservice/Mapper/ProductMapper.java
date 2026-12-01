package com.example.inventoryservice.Mapper;

import com.example.inventoryservice.pojo.Product;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ProductMapper {

    @Select("SELECT COUNT(*) FROM products")
    long countProducts();

    @Select("""
            SELECT product_id, name, price_cents, available_stock
            FROM products
            ORDER BY product_id
            LIMIT #{size} OFFSET #{offset}
            """)
    List<Product> findPage(@Param("offset") int offset, @Param("size") int size);
}