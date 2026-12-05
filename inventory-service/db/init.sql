USE inventory_db;

CREATE TABLE IF NOT EXISTS products (
    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin PRIMARY KEY,
    name TEXT NOT NULL,
    price_cents BIGINT NOT NULL,
    available_stock INT NOT NULL,
    description VARCHAR(2000) NOT NULL DEFAULT '',
    image_key VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ON_SALE',
    revision INT UNSIGNED NOT NULL DEFAULT 0,
    last_change_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    CHECK (status IN ('ON_SALE', 'OFF_SALE', 'DELETED')),
    CHECK (price_cents >= 0),
    CHECK (available_stock >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS product_sku_sequence (
    sequence_id TINYINT PRIMARY KEY,
    last_number BIGINT NOT NULL
) ENGINE=InnoDB;

-- 预留样例商品编号，从已有最大的数字 SKU 之后继续。
INSERT IGNORE INTO product_sku_sequence (sequence_id, last_number) VALUES (1, 1006);
UPDATE product_sku_sequence
SET last_number = GREATEST(last_number, COALESCE((
    SELECT MAX(CAST(SUBSTRING(product_id, 5) AS UNSIGNED))
    FROM products WHERE REGEXP_LIKE(product_id, '^SKU-[0-9]{1,18}$', 'c')
), 0))
WHERE sequence_id = 1;

CREATE TABLE IF NOT EXISTS inventory_operations (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL,
    quantity INT NOT NULL,
    result VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (order_id, operation),
    CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS inventory_batches (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    items TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL COMMENT '原申请的 SKU 和数量',
    result VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    CHECK (result IN ('PENDING', 'DEDUCTED', 'OUT_OF_STOCK', 'RELEASED'))
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='按订单去重的整批库存流水';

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
