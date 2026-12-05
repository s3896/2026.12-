package com.example.inventoryservice.Mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface InventoryBatchMapper {
    // 并发重试争用同一主键。沿用首笔请求参数，不能用新参数覆盖原申请。
    @Insert("""
            INSERT INTO inventory_batches(order_id, items, result) VALUES(#{id}, #{items}, 'PENDING')
            ON DUPLICATE KEY UPDATE order_id = #{id}
            """)
    void prepare(@Param("id") String id, @Param("items") String items);

    @Select("SELECT items, result FROM inventory_batches WHERE order_id = #{id} FOR UPDATE")
    Batch findForUpdate(String id);

    @Update("UPDATE inventory_batches SET result = #{result} WHERE order_id = #{id}")
    void saveResult(@Param("id") String id, @Param("result") String result);

    record Batch(String items, String result) {}
}
