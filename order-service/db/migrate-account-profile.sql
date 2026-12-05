USE order_db;

-- 已有 mall_users 执行一次。默认为原会话版本 0，头像为空。
ALTER TABLE mall_users
    ADD COLUMN credentials_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN avatar_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL;
