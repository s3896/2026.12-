package com.example.inventoryservice.Mapper;

import com.example.inventoryservice.pojo.Product;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface ProductMapper {

    String NAME_FILTER = """
            <where>
                <if test="namePattern != null">name LIKE #{namePattern} ESCAPE '!'</if>
            </where>
            """;

    @Select("<script>SELECT COUNT(*) FROM products " + NAME_FILTER + "</script>")
    long countProducts(@Param("namePattern") String namePattern);

    @Select("<script>" + """
            SELECT product_id, name, price_cents, available_stock
            FROM products
            """ + NAME_FILTER + """
            ORDER BY product_id
            LIMIT #{size} OFFSET #{offset}
            </script>
            """)
    List<Product> findPage(@Param("offset") int offset, @Param("size") int size,
                           @Param("namePattern") String namePattern);

    @Select("select * from products where product_id = #{productId}")
    Product findById(String productId);

    @Update("""
            UPDATE products
            SET available_stock = available_stock - #{quantity}
            WHERE product_id = #{productId} AND available_stock >= #{quantity}
            """)
    int deductAvailableStock(@Param("productId") String productId, @Param("quantity") int quantity);

    // 用一条 UPDATE 完成加库存，避免并发读写覆盖，并防止超过 MySQL 有符号 INT 的上限。
    @Update("""
            UPDATE products
            SET available_stock = available_stock + #{quantity}
            WHERE product_id = #{productId} AND available_stock <= 2147483647 - #{quantity}
            """)
    int releaseAvailableStock(@Param("productId") String productId, @Param("quantity") int quantity);
}
