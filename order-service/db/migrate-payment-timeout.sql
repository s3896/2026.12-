USE order_db;

-- 已有订单库使用此迁移。列和索引在同一条 ALTER 中增加，保留原订单与状态。
SET @payment_timeout_ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'next_payment_attempt_at'
    ),
    'SELECT ''payment timeout schema already applied'' AS migration_result',
    'ALTER TABLE orders
        ADD COLUMN next_payment_attempt_at DATETIME(3) NULL COMMENT ''next close or release attempt in UTC'',
        ADD INDEX idx_orders_payment_attempt (status, next_payment_attempt_at, expires_at, order_id)'
);

PREPARE payment_timeout_migration FROM @payment_timeout_ddl;
EXECUTE payment_timeout_migration;
DEALLOCATE PREPARE payment_timeout_migration;
