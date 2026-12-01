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
            WHERE order_id = #{orderId} AND operation = 'DEDUCT'
            """)
    void completeDeduction(@Param("orderId") String orderId, @Param("result") String result);

    @Select("""
            SELECT product_id, quantity, result
            FROM inventory_operations
            WHERE order_id = #{orderId} AND operation = 'DEDUCT'
            """)
    Deduction findDeduction(@Param("orderId") String orderId);

    record Deduction(String productId, int quantity, String result) {}
}
