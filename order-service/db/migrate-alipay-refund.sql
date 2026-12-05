USE order_db;

-- 一次 ALTER 原子替换状态约束，已有订单和支付流水原样保留。
ALTER TABLE orders
    DROP CHECK chk_orders_status, DROP CHECK chk_orders_expires_at,
    ADD CONSTRAINT chk_orders_status CHECK (
        status IN ('PENDING_STOCK', 'PENDING_PAYMENT', 'PAID', 'REFUNDING', 'REFUND_REVIEW', 'REFUND_RELEASE', 'REFUNDED', 'PENDING_RELEASE', 'CANCELLED', 'REJECTED')
    ),
    ADD CONSTRAINT chk_orders_expires_at CHECK (
        (status IN ('PENDING_STOCK', 'REJECTED') AND expires_at IS NULL)
        OR (status IN ('PENDING_PAYMENT', 'PAID', 'REFUNDING', 'REFUND_REVIEW', 'REFUND_RELEASE', 'REFUNDED', 'PENDING_RELEASE', 'CANCELLED') AND expires_at IS NOT NULL)
    );

CREATE TABLE IF NOT EXISTS alipay_sandbox_refunds (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    out_request_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    requested_at DATETIME(3) NOT NULL,
    confirmed_at DATETIME(3) NULL,
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NULL,
    KEY idx_refund_due (next_attempt_at, order_id),
    FOREIGN KEY (order_id) REFERENCES alipay_sandbox_payments (order_id)
) ENGINE=InnoDB COMMENT='沙箱整单退款，时间统一为 UTC';
