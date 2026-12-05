USE inventory_db;

-- 在商品管理迁移之后执行。历史商品保留原价格、库存和版本。
ALTER TABLE products
    ADD COLUMN last_change_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL;
