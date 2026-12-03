USE order_db;

-- 给已有订单库增加库存对账标记。保留现有订单、状态与待处理时间。
SET @inventory_review_ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'inventory_error_code'
    ),
    'SELECT ''inventory review schema already applied'' AS migration_result',
    'ALTER TABLE orders ADD COLUMN inventory_error_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL'
);

PREPARE inventory_review_migration FROM @inventory_review_ddl;
EXECUTE inventory_review_migration;
DEALLOCATE PREPARE inventory_review_migration;
