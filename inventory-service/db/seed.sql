-- 联调样例数据（在库存库建表之后执行）
--
-- 本机执行：
--   mysql -u root -p < inventory-service/db/seed.sql
--
-- 只写入文档中约定的样例商品：SKU-1001，单价 16800 分，初始可售 12 件。
-- 已存在时不改动库存，避免重复执行把联调中消耗的库存重置回 12。

USE inventory_db;

INSERT INTO products (product_id, name, price_cents, available_stock)
VALUES ('SKU-1001', '手冲细口壶', 16800, 12)
ON DUPLICATE KEY UPDATE product_id = product_id;

-- 接口文档中“GET /api/products?page=2&size=2 返回 1 条、total 为 3”的分页用例，
-- 需要库存库中至少有 3 个商品。其余商品的编号、名称、价格以现有联调库为准，
-- 不要凭空编造；可从本机库导出后追加：
--   mysqldump -u root -p --no-create-info --skip-triggers inventory_db products >> inventory-service/db/seed.sql
