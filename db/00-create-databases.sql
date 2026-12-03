-- 建库与账号脚本（用数据库管理账号执行，例如 root）
--
-- 作用：只创建两个空库和两个受限账号，不创建任何表。
--       表结构由各服务的 db/init.sql 创建，联调数据由 inventory-service/db/seed.sql 写入。
--
-- 运行前必做：
--   1. 复制为 db/00-create-databases.local.sql，在本机副本里替换四处 CHANGE_ME_*。
--   2. 把同样的密码填进 IDEA 运行配置：ORDER_DB_PASSWORD、INVENTORY_DB_PASSWORD。
--   3. 改好的脚本不要提交到仓库，密码只留在本机。
--
-- 在项目根目录启动 mysql 客户端后执行：
--   SOURCE db/00-create-databases.local.sql;
--
-- 说明：这里同时为 localhost 和 127.0.0.1 建账号。MySQL 开启 skip_name_resolve
--       后不会把 127.0.0.1 解析成 localhost，只建其中一个会出现“账号密码都对却连不上”。
--       容器或跨机联调时，把 host 从这两者改成 '%'。

CREATE DATABASE IF NOT EXISTS order_db
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE DATABASE IF NOT EXISTS inventory_db
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 订单服务账号：只读写 order_db，不授予建表权限。
CREATE USER IF NOT EXISTS 'order_app'@'localhost' IDENTIFIED BY 'CHANGE_ME_order_db';
CREATE USER IF NOT EXISTS 'order_app'@'127.0.0.1' IDENTIFIED BY 'CHANGE_ME_order_db';

GRANT SELECT, INSERT, UPDATE, DELETE ON order_db.* TO 'order_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON order_db.* TO 'order_app'@'127.0.0.1';

-- 库存服务账号：只读写 inventory_db，不授予建表权限。
CREATE USER IF NOT EXISTS 'inventory_app'@'localhost' IDENTIFIED BY 'CHANGE_ME_inventory_db';
CREATE USER IF NOT EXISTS 'inventory_app'@'127.0.0.1' IDENTIFIED BY 'CHANGE_ME_inventory_db';

GRANT SELECT, INSERT, UPDATE, DELETE ON inventory_db.* TO 'inventory_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON inventory_db.* TO 'inventory_app'@'127.0.0.1';

-- 账号已存在时 CREATE USER IF NOT EXISTS 不会改密码。需要重置密码就改用：
--   ALTER USER 'order_app'@'localhost' IDENTIFIED BY '新密码';
--   ALTER USER 'order_app'@'127.0.0.1' IDENTIFIED BY '新密码';
