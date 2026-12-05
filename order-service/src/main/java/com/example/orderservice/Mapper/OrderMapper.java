package com.example.orderservice.Mapper;

import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.OrderLine;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderMapper {

    String SELECT_ORDER = """
            SELECT order_id, buyer_id, idempotency_key,
                   product_id, product_name, unit_price_cents,
                   quantity, amount_cents, status, item_count,
                   expires_at, cancel_reason, created_at, updated_at
            FROM orders
            """;

    @Select(SELECT_ORDER + """
            WHERE buyer_id = #{buyerId}
              AND idempotency_key = #{idempotencyKey}
            """)
    Order findByBuyerAndIdempotencyKey(
            @Param("buyerId") String buyerId,
            @Param("idempotencyKey") String idempotencyKey
    );

    @Select(SELECT_ORDER + "WHERE order_id = #{orderId} AND buyer_id = #{buyerId}")
    Order findByIdAndBuyer(@Param("orderId") String orderId, @Param("buyerId") String buyerId);

    @Select(SELECT_ORDER + "WHERE order_id = #{orderId} AND buyer_id = #{buyerId} FOR UPDATE")
    Order findByIdAndBuyerForUpdate(@Param("orderId") String orderId, @Param("buyerId") String buyerId);

    @Select(SELECT_ORDER + "WHERE order_id = #{id} FOR UPDATE")
    Order findByIdForUpdate(String id);

    // 异步通知只含商户单号。订单归属从本地已签发的支付记录取得。
    @Select("""
            SELECT o.buyer_id FROM orders o
            JOIN alipay_sandbox_payments p ON p.order_id = o.order_id
            WHERE p.out_trade_no = #{outTradeNo}
            """)
    String findBuyerByOutTradeNo(@Param("outTradeNo") String outTradeNo);

    @Select("SELECT UTC_TIMESTAMP(3)")
    LocalDateTime databaseUtcNow();

    @Update("""
            UPDATE orders
            SET status = 'PAID', updated_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{orderId} AND status = 'PENDING_PAYMENT'
            """)
    int markPaid(@Param("orderId") String orderId);

    // 每轮扫描的条数由配置决定，积压时调大需要同步评估连接池容量。
    @Select(SELECT_ORDER + """
            WHERE status = 'PENDING_PAYMENT'
              AND expires_at <= UTC_TIMESTAMP(3)
              AND (expires_at <= TIMESTAMPADD(SECOND, -5, UTC_TIMESTAMP(3))
                   OR NOT EXISTS (SELECT 1 FROM alipay_sandbox_payments p WHERE p.order_id = orders.order_id))
              AND (next_payment_attempt_at IS NULL OR next_payment_attempt_at <= UTC_TIMESTAMP(3))
            ORDER BY next_payment_attempt_at, expires_at, order_id
            LIMIT #{limit}
            """)
    List<Order> findDuePaymentClosures(@Param("limit") int limit);

    @Select(SELECT_ORDER + """
            WHERE ((status = 'PENDING_RELEASE' AND cancel_reason = 'PAYMENT_TIMEOUT') OR status = 'REFUND_RELEASE')
              AND inventory_error_code IS NULL
              AND (next_payment_attempt_at IS NULL OR next_payment_attempt_at <= UTC_TIMESTAMP(3))
            ORDER BY next_payment_attempt_at, expires_at, order_id
            LIMIT #{limit}
            """)
    List<Order> findDueStockReleases(@Param("limit") int limit);

    // 用单条条件更新认领本次尝试。进程退出后，其他实例到期可以重新认领。
    @Update("""
            UPDATE orders
            SET next_payment_attempt_at = TIMESTAMPADD(SECOND, 30, UTC_TIMESTAMP(3))
            WHERE order_id = #{orderId} AND status = #{status}
              AND inventory_error_code IS NULL
              AND (status = 'REFUND_RELEASE' OR expires_at <= UTC_TIMESTAMP(3))
              AND (next_payment_attempt_at IS NULL OR next_payment_attempt_at <= UTC_TIMESTAMP(3))
            """)
    int claimPaymentTimeoutAttempt(@Param("orderId") String orderId, @Param("status") String status);

    // 保留待处理状态。人工核对之前，定时任务不再重发确定有问题的请求。
    @Update("""
            UPDATE orders SET inventory_error_code = #{code}, updated_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{orderId} AND status = #{status} AND inventory_error_code IS NULL
            """)
    int markInventoryReview(@Param("orderId") String orderId, @Param("status") String status,
                            @Param("code") String code);

    @Update("""
            UPDATE orders
            SET status = 'PENDING_RELEASE', cancel_reason = 'PAYMENT_TIMEOUT',
                next_payment_attempt_at = NULL, updated_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{orderId} AND status = 'PENDING_PAYMENT' AND expires_at <= UTC_TIMESTAMP(3)
            """)
    int markPendingRelease(@Param("orderId") String orderId);

    @Update("""
            UPDATE orders
            SET status = CASE WHEN status = 'REFUND_RELEASE' THEN 'REFUNDED' ELSE 'CANCELLED' END,
                next_payment_attempt_at = NULL, updated_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{orderId}
              AND ((status = 'PENDING_RELEASE' AND cancel_reason = 'PAYMENT_TIMEOUT') OR status = 'REFUND_RELEASE')
              AND inventory_error_code IS NULL
            """)
    int completeStockRelease(@Param("orderId") String orderId);


    String BUYER_ORDER_FILTER = " WHERE buyer_id = #{buyerId} AND (#{refundOnly} = FALSE OR status LIKE 'REFUND%') ";

    @Select("SELECT COUNT(*) FROM orders" + BUYER_ORDER_FILTER)
    long countByBuyer(@Param("buyerId") String buyerId, @Param("refundOnly") boolean refundOnly);

    @Select(SELECT_ORDER + BUYER_ORDER_FILTER + """
            ORDER BY created_at DESC, order_id DESC
            LIMIT #{size} OFFSET #{offset}
            """)
    List<Order> findPageByBuyer(@Param("buyerId") String buyerId, @Param("size") int size,
                               @Param("offset") int offset, @Param("refundOnly") boolean refundOnly);

    @Select(SELECT_ORDER + """
            WHERE status = 'PENDING_STOCK'
              AND inventory_error_code IS NULL
              AND (next_stock_attempt_at <= UTC_TIMESTAMP(3)
                   OR (next_stock_attempt_at IS NULL
                       AND updated_at <= TIMESTAMPADD(SECOND, -5, UTC_TIMESTAMP(3))))
            ORDER BY next_stock_attempt_at, order_id
            LIMIT 10
            """)
    List<Order> findDueStockOrders();

    @Update("""
            UPDATE orders
            SET next_stock_attempt_at = TIMESTAMPADD(
                    SECOND, CAST(LEAST(60, 5 * POW(2, LEAST(stock_attempts, 4))) AS SIGNED), UTC_TIMESTAMP(3)),
                stock_attempts = stock_attempts + 1
            WHERE order_id = #{orderId} AND status = 'PENDING_STOCK'
              AND inventory_error_code IS NULL
              AND (next_stock_attempt_at IS NULL OR next_stock_attempt_at <= UTC_TIMESTAMP(3))
            """)
    int claimStockAttempt(@Param("orderId") String orderId);

    @Update("""
            UPDATE orders
            SET updated_at = UTC_TIMESTAMP(3),
                expires_at = CASE WHEN #{deducted} THEN TIMESTAMPADD(MINUTE, 15, updated_at) ELSE NULL END,
                status = CASE WHEN #{deducted} THEN 'PENDING_PAYMENT' ELSE 'REJECTED' END,
                next_stock_attempt_at = NULL
            WHERE order_id = #{orderId} AND status = 'PENDING_STOCK' AND inventory_error_code IS NULL
            """)
    int completeStockAttempt(@Param("orderId") String orderId, @Param("deducted") boolean deducted);

    @Insert("""
        INSERT INTO orders (
            order_id, buyer_id, idempotency_key,
            product_id, product_name, unit_price_cents, quantity, amount_cents, item_count,
            status, created_at, updated_at
        ) VALUES (
            #{orderId}, #{buyerId}, #{idempotencyKey},
            #{productId}, #{productName}, #{unitPriceCents}, #{quantity}, #{amountCents}, #{itemCount},
            #{status}, #{createdAt}, #{updatedAt}
        )
        """)
    void insert(Order order);

    @Insert("""
            INSERT INTO order_items(order_id, product_id, product_name, unit_price_cents, quantity)
            VALUES(#{orderId}, #{item.productId}, #{item.productName}, #{item.unitPriceCents}, #{item.quantity})
            """)
    void insertItem(@Param("orderId") String orderId, @Param("item") OrderLine item);

    @Select("""
            SELECT product_id, product_name, unit_price_cents, quantity
            FROM order_items WHERE order_id = #{orderId} ORDER BY product_id
            """)
    List<OrderLine> findItems(String orderId);
}
