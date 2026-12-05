package com.example.inventoryservice.Mapper;

import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface ProductAssetMapper {
    @Insert("INSERT INTO product_changes(event_id, payload, created_at) VALUES(#{id}, #{payload}, UTC_TIMESTAMP(6))")
    void saveChange(@Param("id") String id, @Param("payload") String payload);

    @Select("SELECT CASE WHEN exported_at IS NULL THEN 'PENDING' ELSE 'SYNCED' END FROM product_changes WHERE event_id = #{id}")
    String syncStatus(String id);

    @Select("SELECT event_id FROM product_changes WHERE exported_at IS NULL ORDER BY created_at, event_id LIMIT 25")
    List<String> pendingChangeIds();

    @Select("""
            SELECT event_id, CAST(payload AS CHAR CHARACTER SET utf8mb4) AS payload
            FROM product_changes WHERE event_id = #{id} AND exported_at IS NULL
            """)
    Change findPendingChange(String id);

    @Update("UPDATE product_changes SET exported_at = UTC_TIMESTAMP(6) WHERE event_id = #{id} AND exported_at IS NULL")
    void markExported(String id);

    @Insert("""
            INSERT INTO product_media(image_key, delete_after)
            VALUES(#{key}, UTC_TIMESTAMP(6) + INTERVAL 1 DAY)
            """)
    void stageUpload(String key);

    @Update("""
            UPDATE product_media SET delete_after = NULL
            WHERE image_key = #{key} AND delete_after > UTC_TIMESTAMP(6)
            """)
    int activate(String key);

    @Update("UPDATE product_media SET delete_after = UTC_TIMESTAMP(6) + INTERVAL 30 DAY WHERE image_key = #{key}")
    void retire(String key);

    @Select("""
            SELECT image_key FROM product_media WHERE delete_after <= UTC_TIMESTAMP(6)
            ORDER BY delete_after LIMIT 25
            """)
    List<String> expiredImages();

    @Delete("DELETE FROM product_media WHERE image_key = #{key} AND delete_after <= UTC_TIMESTAMP(6)")
    void markDeleted(String key);

    record Change(String eventId, String payload) {}
}
