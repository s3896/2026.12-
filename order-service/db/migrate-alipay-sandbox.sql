USE order_db;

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
