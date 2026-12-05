-- 已有库执行一次。两个服务应在迁移完成后统一启动。
USE order_db;
ALTER TABLE orders
    ADD COLUMN item_count TINYINT UNSIGNED NOT NULL DEFAULT 1 CHECK (item_count BETWEEN 1 AND 10),
    DROP CHECK chk_orders_amount,
    ADD CONSTRAINT chk_orders_amount CHECK (
        unit_price_cents >= 0 AND amount_cents >= 0
        AND ((item_count = 1 AND amount_cents = CAST(unit_price_cents AS DECIMAL(30, 0)) * quantity)
            OR (item_count > 1 AND unit_price_cents = 0))
    );

CREATE TABLE IF NOT EXISTS order_items (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL,
    product_name TEXT NOT NULL,
    unit_price_cents BIGINT NOT NULL CHECK (unit_price_cents >= 0),
    quantity INT NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, product_id),
    FOREIGN KEY (order_id) REFERENCES orders (order_id)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='合并结算商品与价格快照';

USE inventory_db;
CREATE TABLE IF NOT EXISTS inventory_batches (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    items TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL COMMENT '原申请的 SKU 和数量',
    result VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    CHECK (result IN ('PENDING', 'DEDUCTED', 'OUT_OF_STOCK', 'RELEASED'))
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='按订单去重的整批库存流水';
