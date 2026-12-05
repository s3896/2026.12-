USE order_db;

-- 在旧退款建表脚本之后执行一次，执行期间停止订单服务。
ALTER TABLE orders
    DROP CHECK chk_orders_status, DROP CHECK chk_orders_expires_at,
    ADD CONSTRAINT chk_orders_status CHECK (
        status IN ('PENDING_STOCK', 'PENDING_PAYMENT', 'PAID', 'REFUND_PENDING', 'REFUND_REJECTED', 'REFUNDING', 'REFUND_REVIEW', 'REFUND_RELEASE', 'REFUNDED', 'PENDING_RELEASE', 'CANCELLED', 'REJECTED')
    ),
    ADD CONSTRAINT chk_orders_expires_at CHECK (
        (status IN ('PENDING_STOCK', 'REJECTED') AND expires_at IS NULL)
        OR (status IN ('PENDING_PAYMENT', 'PAID', 'REFUND_PENDING', 'REFUND_REJECTED', 'REFUNDING', 'REFUND_REVIEW', 'REFUND_RELEASE', 'REFUNDED', 'PENDING_RELEASE', 'CANCELLED') AND expires_at IS NOT NULL)
    );

ALTER TABLE alipay_sandbox_refunds
    ADD COLUMN review_decision VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN reviewed_by VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN reviewed_at DATETIME(3) NULL,
    ADD CONSTRAINT chk_refund_review CHECK (
        (review_decision IS NULL AND reviewed_by IS NULL AND reviewed_at IS NULL)
        OR (review_decision IS NOT NULL AND review_decision IN ('APPROVED', 'REJECTED')
            AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL)
    );

-- 还没发起过退款的旧申请回到待审核。已确认的历史流水保留原样，已尝试的流水由新版后台核对。
UPDATE orders o JOIN alipay_sandbox_refunds r ON r.order_id = o.order_id
SET o.status = 'REFUND_PENDING', o.updated_at = UTC_TIMESTAMP(3), r.next_attempt_at = NULL
WHERE o.status = 'REFUNDING' AND r.attempts = 0 AND r.confirmed_at IS NULL;
