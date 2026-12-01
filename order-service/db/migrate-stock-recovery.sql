USE order_db;

-- MySQL 8 的单条 ALTER 原子添加恢复所需的列和索引，已有订单原样保留。
SET @stock_recovery_ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'stock_attempts'
    ),
    'SELECT ''stock recovery schema already applied'' AS migration_result',
    'ALTER TABLE orders
        ADD COLUMN stock_attempts BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT ''扣减请求尝试次数'',
        ADD COLUMN next_stock_attempt_at DATETIME(3) NULL COMMENT ''下次可尝试扣减的时间，UTC'',
        ADD INDEX idx_orders_stock_recovery (status, next_stock_attempt_at, order_id)'
);
PREPARE stock_recovery_migration FROM @stock_recovery_ddl;
EXECUTE stock_recovery_migration;
DEALLOCATE PREPARE stock_recovery_migration;
