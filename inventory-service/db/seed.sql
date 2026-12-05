-- 联调样例数据（在库存库建表之后执行）
--
-- 本机执行：
--   mysql -u root -p < inventory-service/db/seed.sql
--
-- 空库可直接加载这些样例。已存在的商品保留原名称、价格和库存。

USE inventory_db;

INSERT INTO products (product_id, name, price_cents, available_stock)
VALUES ('SKU-1001', '手冲细口壶', 16800, 12),
       ('SKU-1002', '玻璃滤杯', 6800, 18),
       ('SKU-1003', '陶瓷咖啡杯', 5800, 8),
       ('SKU-1004', '手摇磨豆机', 12800, 12),
       ('SKU-1005', '电子咖啡秤', 8900, 16),
       ('SKU-1006', '玻璃分享壶', 4900, 14)
ON DUPLICATE KEY UPDATE product_id = product_id;
