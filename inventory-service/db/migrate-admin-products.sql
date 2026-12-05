USE inventory_db;

-- 已有商品继续上架，原始封面由前端按 SKU 读取。保留已有库存和流水。
ALTER TABLE products
    ADD COLUMN description VARCHAR(2000) NOT NULL DEFAULT '',
    ADD COLUMN image_key VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ON_SALE',
    ADD COLUMN revision INT UNSIGNED NOT NULL DEFAULT 0,
    ADD CONSTRAINT products_status_check CHECK (status IN ('ON_SALE', 'OFF_SALE', 'DELETED'));

CREATE TABLE IF NOT EXISTS product_changes (
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    payload JSON NOT NULL,
    created_at DATETIME(6) NOT NULL,
    exported_at DATETIME(6) NULL,
    KEY product_changes_pending (exported_at, created_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS product_media (
    image_key VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    delete_after DATETIME(6) NULL,
    KEY product_media_expiring (delete_after)
) ENGINE=InnoDB;
