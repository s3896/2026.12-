USE inventory_db;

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
