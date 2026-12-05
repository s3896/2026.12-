package com.example.inventoryservice.Mapper;

import com.example.inventoryservice.pojo.Product;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface ProductMapper {

    String PRODUCT_COLUMNS = "product_id, name, price_cents, available_stock, description, image_key, status, revision";
    String LIST_FILTER = """
            <choose>
                <when test="admin">WHERE status != 'DELETED'</when>
                <otherwise>WHERE status = 'ON_SALE'</otherwise>
            </choose>
            <if test="namePattern != null">
                AND (name LIKE #{namePattern} ESCAPE '!'
                <if test="admin">OR product_id LIKE #{namePattern} ESCAPE '!'</if>)
            </if>
            """;

    @Select("<script>SELECT COUNT(*) FROM products " + LIST_FILTER + "</script>")
    long countProducts(@Param("namePattern") String namePattern, @Param("admin") boolean admin);

    @Select("<script>SELECT " + PRODUCT_COLUMNS + """
            <if test="admin">
                , (SELECT CASE WHEN exported_at IS NULL THEN 'PENDING' ELSE 'SYNCED' END
                   FROM product_changes WHERE event_id = products.last_change_id) AS cloud_sync_status
            </if>
            FROM products
            """ + LIST_FILTER + """
            ORDER BY product_id
            LIMIT #{size} OFFSET #{offset}
            </script>
            """)
    List<Product> findPage(@Param("offset") int offset, @Param("size") int size,
                           @Param("namePattern") String namePattern, @Param("admin") boolean admin);

    @Select("SELECT " + PRODUCT_COLUMNS + " FROM products WHERE product_id = #{productId} AND status = 'ON_SALE'")
    Product findById(String productId);

    @Select("SELECT " + PRODUCT_COLUMNS + ", last_change_id FROM products WHERE product_id = #{productId} FOR UPDATE")
    Product lockProduct(String productId);

    @Insert("""
            INSERT INTO products(product_id, name, price_cents, available_stock, description, status, revision, last_change_id)
            VALUES(#{productId}, #{name}, #{priceCents}, #{availableStock}, #{description}, #{status}, #{revision}, #{lastChangeId})
            """)
    void insertCatalog(Product product);

    @Select("SELECT last_number FROM product_sku_sequence WHERE sequence_id = 1 FOR UPDATE")
    Long lockSkuSequence();

    @Update("UPDATE product_sku_sequence SET last_number = #{number} WHERE sequence_id = 1")
    void saveSkuSequence(@Param("number") long number);

    @Update("""
            UPDATE products SET description = #{description}, image_key = #{imageKey},
                status = #{status}, revision = #{revision}, price_cents = #{priceCents},
                available_stock = #{availableStock}, last_change_id = #{lastChangeId}
            WHERE product_id = #{productId}
            """)
    int updateCatalog(Product product);

    @Select("SELECT available_stock FROM products WHERE product_id = #{productId} AND status = 'ON_SALE' FOR UPDATE")
    Integer lockAvailableStock(String productId);

    @Update("""
            UPDATE products
            SET available_stock = available_stock - #{quantity}
            WHERE product_id = #{productId} AND status = 'ON_SALE' AND available_stock >= #{quantity}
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
