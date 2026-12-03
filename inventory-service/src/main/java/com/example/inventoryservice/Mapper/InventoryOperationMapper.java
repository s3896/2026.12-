package com.example.inventoryservice.Mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface InventoryOperationMapper {

    @Insert("""
            INSERT INTO inventory_operations (order_id, operation, product_id, quantity, result)
            VALUES (#{orderId}, 'DEDUCT', #{productId}, #{quantity}, 'PENDING')
            """)
    void insertDeduction(@Param("orderId") String orderId, @Param("productId") String productId,
                         @Param("quantity") int quantity);

    @Update("""
            UPDATE inventory_operations SET result = #{result}
            WHERE order_id = #{orderId} AND operation = 'DEDUCT' AND result = 'PENDING'
            """)
    int completeDeduction(@Param("orderId") String orderId, @Param("result") String result);

    @Select("""
            SELECT product_id, quantity, result
            FROM inventory_operations
            WHERE order_id = #{orderId} AND operation = 'DEDUCT'
            """)
    OperationRecord findDeduction(@Param("orderId") String orderId);

    // 同一个订单只允许插入一条 RELEASE 流水，数据库主键负责拦住并发重试。
    @Insert("""
            INSERT INTO inventory_operations (order_id, operation, product_id, quantity, result)
            VALUES (#{orderId}, 'RELEASE', #{productId}, #{quantity}, 'PENDING')
            """)
    void insertRelease(@Param("orderId") String orderId, @Param("productId") String productId,
                       @Param("quantity") int quantity);

    @Update("""
            UPDATE inventory_operations SET result = 'RELEASED'
            WHERE order_id = #{orderId} AND operation = 'RELEASE' AND result = 'PENDING'
            """)
    int completeRelease(@Param("orderId") String orderId);

    @Select("""
            SELECT product_id, quantity, result
            FROM inventory_operations
            WHERE order_id = #{orderId} AND operation = 'RELEASE'
            """)
    OperationRecord findRelease(@Param("orderId") String orderId);

    record OperationRecord(String productId, int quantity, String result) {}
}
