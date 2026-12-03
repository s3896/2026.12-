package com.example.orderservice.Mapper;

import com.example.orderservice.pojo.Order;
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
                   quantity, amount_cents, status,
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

    @Select("SELECT UTC_TIMESTAMP(3)")
    LocalDateTime databaseUtcNow();

    @Update("""
            UPDATE orders
            SET status = 'PAID', updated_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{orderId} AND status = 'PENDING_PAYMENT'
            """)
    int markPaid(@Param("orderId") String orderId);


    @Select("SELECT COUNT(*) FROM orders WHERE buyer_id = #{buyerId}")
    long countByBuyer(@Param("buyerId") String buyerId);

    @Select(SELECT_ORDER + """
            WHERE buyer_id = #{buyerId}
            ORDER BY created_at DESC, order_id DESC
            LIMIT #{size} OFFSET #{offset}
            """)
    List<Order> findPageByBuyer(@Param("buyerId") String buyerId, @Param("size") int size,
                               @Param("offset") int offset);

    @Select(SELECT_ORDER + """
            WHERE status = 'PENDING_STOCK'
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
              AND (next_stock_attempt_at IS NULL OR next_stock_attempt_at <= UTC_TIMESTAMP(3))
            """)
    int claimStockAttempt(@Param("orderId") String orderId);

    @Update("""
            UPDATE orders
            SET updated_at = UTC_TIMESTAMP(3),
                expires_at = CASE WHEN #{deducted} THEN TIMESTAMPADD(MINUTE, 15, updated_at) ELSE NULL END,
                status = CASE WHEN #{deducted} THEN 'PENDING_PAYMENT' ELSE 'REJECTED' END,
                next_stock_attempt_at = NULL
            WHERE order_id = #{orderId} AND status = 'PENDING_STOCK'
            """)
    void completeStockAttempt(@Param("orderId") String orderId, @Param("deducted") boolean deducted);

    @Insert("""
        INSERT INTO orders (
            order_id, buyer_id, idempotency_key,
            product_id, product_name, unit_price_cents, quantity, amount_cents,
            status, created_at, updated_at
        ) VALUES (
            #{orderId}, #{buyerId}, #{idempotencyKey},
            #{productId}, #{productName}, #{unitPriceCents}, #{quantity}, #{amountCents},
            #{status}, #{createdAt}, #{updatedAt}
        )
        """)
    void insert(Order order);
}
