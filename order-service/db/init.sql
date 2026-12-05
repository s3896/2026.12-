-- 第一步：选择订单服务的数据库。
USE order_db;

-- 第二步：定义订单主表。金额以人民币分保存，所有 DATETIME 值统一写 UTC。
CREATE TABLE IF NOT EXISTS orders (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Java 生成的 UUID v4',
    buyer_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '订单所属买家',
    idempotency_key VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL COMMENT '同一次下单重试沿用的键',

    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL COMMENT '商品库存服务中的 SKU 标识',
    product_name TEXT NOT NULL COMMENT '下单时的商品名称快照',
    unit_price_cents BIGINT NOT NULL COMMENT '下单时的商品单价快照，单位分',
    quantity INT NOT NULL COMMENT '购买件数',
    amount_cents BIGINT NOT NULL COMMENT '订单总额，单位分',
    item_count TINYINT UNSIGNED NOT NULL DEFAULT 1 CHECK (item_count BETWEEN 1 AND 10) COMMENT '不同 SKU 数',

    status VARCHAR(20) COLLATE utf8mb4_0900_bin NOT NULL COMMENT '订单当前状态',
    expires_at DATETIME(3) NULL COMMENT '首次进入待支付时设置的截止时间，UTC',
    next_payment_attempt_at DATETIME(3) NULL COMMENT '下次可尝试超时关单或回补的时间，UTC',
    inventory_error_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '库存请求需人工核对的原因',
    cancel_reason VARCHAR(20) COLLATE utf8mb4_0900_bin NULL COMMENT '待回补或已取消时的原因',
    created_at DATETIME(3) NOT NULL COMMENT '订单创建时间，UTC',
    updated_at DATETIME(3) NOT NULL COMMENT '订单最后修改时间，UTC',
    stock_attempts BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '扣减请求尝试次数',
    next_stock_attempt_at DATETIME(3) NULL COMMENT '下次可尝试扣减的时间，UTC',

    -- 第三步：按订单号查单、阻止重复下单、查询买家列表、扫描到期待支付订单。
    PRIMARY KEY (order_id),
    UNIQUE KEY uk_orders_buyer_idempotency (buyer_id, idempotency_key),
    KEY idx_orders_buyer_created (buyer_id, created_at DESC, order_id DESC),
    KEY idx_orders_status_expires (status, expires_at, order_id),
    KEY idx_orders_payment_attempt (status, next_payment_attempt_at, expires_at, order_id),
    KEY idx_orders_stock_recovery (status, next_stock_attempt_at, order_id),

    -- 第四步：约束金额、状态及关联字段。
    CONSTRAINT chk_orders_quantity CHECK (quantity > 0),
    CONSTRAINT chk_orders_amount CHECK (
        unit_price_cents >= 0 AND amount_cents >= 0
        AND ((item_count = 1 AND amount_cents = CAST(unit_price_cents AS DECIMAL(30, 0)) * quantity)
            OR (item_count > 1 AND unit_price_cents = 0))
    ),
    CONSTRAINT chk_orders_status CHECK (
        status IN ('PENDING_STOCK', 'PENDING_PAYMENT', 'PAID', 'REFUND_PENDING', 'REFUND_REJECTED', 'REFUNDING', 'REFUND_REVIEW', 'REFUND_RELEASE', 'REFUNDED', 'PENDING_RELEASE', 'CANCELLED', 'REJECTED')
    ),
    CONSTRAINT chk_orders_expires_at CHECK (
        (status IN ('PENDING_STOCK', 'REJECTED') AND expires_at IS NULL)
        OR (status IN ('PENDING_PAYMENT', 'PAID', 'REFUND_PENDING', 'REFUND_REJECTED', 'REFUNDING', 'REFUND_REVIEW', 'REFUND_RELEASE', 'REFUNDED', 'PENDING_RELEASE', 'CANCELLED') AND expires_at IS NOT NULL)
    ),
    CONSTRAINT chk_orders_cancel_reason CHECK (
        (status IN ('PENDING_RELEASE', 'CANCELLED') AND cancel_reason IS NOT NULL
            AND cancel_reason IN ('PAYMENT_FAILED', 'PAYMENT_TIMEOUT'))
        OR (status NOT IN ('PENDING_RELEASE', 'CANCELLED') AND cancel_reason IS NULL)
    )
) ENGINE = InnoDB DEFAULT CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '订单主表，多商品明细在 order_items';

CREATE TABLE IF NOT EXISTS order_items (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL,
    product_name TEXT NOT NULL,
    unit_price_cents BIGINT NOT NULL CHECK (unit_price_cents >= 0),
    quantity INT NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, product_id),
    FOREIGN KEY (order_id) REFERENCES orders (order_id)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='合并结算商品与价格快照';

CREATE TABLE IF NOT EXISTS alipay_sandbox_payments (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '商城订单号',
    out_trade_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '发送给支付宝的商户支付单号',
    amount_cents BIGINT NOT NULL COMMENT '预期支付金额，单位分',
    trade_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '确认支付后的支付宝交易号',
    created_at DATETIME(3) NOT NULL COMMENT '支付单创建时间，UTC',
    paid_at DATETIME(3) NULL COMMENT '订单服务确认支付成功时间，UTC',

    PRIMARY KEY (order_id),
    UNIQUE KEY uk_alipay_sandbox_out_trade_no (out_trade_no),
    UNIQUE KEY uk_alipay_sandbox_trade_no (trade_no),
    CONSTRAINT fk_alipay_sandbox_payment_order FOREIGN KEY (order_id) REFERENCES orders (order_id),
    CONSTRAINT chk_alipay_sandbox_payment_amount CHECK (amount_cents >= 0),
    CONSTRAINT chk_alipay_sandbox_payment_confirmation CHECK (
        (trade_no IS NULL AND paid_at IS NULL)
        OR (trade_no IS NOT NULL AND paid_at IS NOT NULL)
    )
) ENGINE = InnoDB DEFAULT CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
    COMMENT = '支付宝沙箱支付记录，每笔订单只生成一笔商户支付单';

CREATE TABLE IF NOT EXISTS alipay_sandbox_refunds (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    out_request_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    requested_at DATETIME(3) NOT NULL,
    confirmed_at DATETIME(3) NULL,
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NULL,
    review_decision VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reviewed_by VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reviewed_at DATETIME(3) NULL,
    CONSTRAINT chk_refund_review CHECK (
        (review_decision IS NULL AND reviewed_by IS NULL AND reviewed_at IS NULL)
        OR (review_decision IS NOT NULL AND review_decision IN ('APPROVED', 'REJECTED')
            AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL)
    ),
    KEY idx_refund_due (next_attempt_at, order_id),
    FOREIGN KEY (order_id) REFERENCES alipay_sandbox_payments (order_id)
) ENGINE=InnoDB COMMENT='沙箱整单退款，时间统一为 UTC';

CREATE TABLE IF NOT EXISTS mall_users (
    user_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    display_name VARCHAR(64) NOT NULL,
    password_hash VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    role VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL CHECK (role IN ('USER', 'ADMIN')),
    credentials_version BIGINT NOT NULL DEFAULT 0,
    avatar_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4;
