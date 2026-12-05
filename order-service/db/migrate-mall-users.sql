USE order_db;

-- 新增账号表。已有订单继续使用原 buyer_id。
CREATE TABLE IF NOT EXISTS mall_users (
    user_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    display_name VARCHAR(64) NOT NULL,
    password_hash VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    role VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL CHECK (role IN ('USER', 'ADMIN'))
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4;
