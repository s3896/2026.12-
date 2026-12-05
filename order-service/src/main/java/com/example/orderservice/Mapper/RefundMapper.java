package com.example.orderservice.Mapper;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface RefundMapper {
    record Refund(String orderId, String outRequestNo, long amountCents, int attempts, String reviewDecision) {}

    @Insert("""
            INSERT INTO alipay_sandbox_refunds(order_id, out_request_no, amount_cents, requested_at)
            VALUES(#{id}, #{requestNo}, #{amount}, UTC_TIMESTAMP(3))
            """)
    void insert(@Param("id") String id, @Param("requestNo") String requestNo, @Param("amount") long amount);

    @Select("""
            SELECT r.order_id FROM alipay_sandbox_refunds r
            JOIN orders o ON o.order_id = r.order_id
            WHERE o.status = 'REFUNDING' AND r.next_attempt_at <= UTC_TIMESTAMP(3)
              AND (r.review_decision = 'APPROVED' OR (r.review_decision IS NULL AND r.attempts > 0))
            ORDER BY r.next_attempt_at, r.order_id LIMIT 10
            """)
    List<String> due();

    // 先认领再联系支付宝。服务在网络调用中退出时，下一轮会接手同一退款单。
    @Update("""
            UPDATE alipay_sandbox_refunds
            SET attempts = attempts + 1, next_attempt_at = TIMESTAMPADD(SECOND, 60, UTC_TIMESTAMP(3))
            WHERE order_id = #{id} AND next_attempt_at <= UTC_TIMESTAMP(3) AND confirmed_at IS NULL
              AND (review_decision = 'APPROVED' OR (review_decision IS NULL AND attempts > 0))
            """)
    int claim(String id);

    @Select("""
            SELECT order_id, out_request_no, amount_cents, attempts, review_decision
            FROM alipay_sandbox_refunds WHERE order_id = #{id}
            """)
    Refund find(String id);

    @Update("""
            UPDATE alipay_sandbox_refunds
            SET review_decision = #{decision}, reviewed_by = #{admin}, reviewed_at = UTC_TIMESTAMP(3),
                next_attempt_at = CASE WHEN #{decision} = 'APPROVED' THEN UTC_TIMESTAMP(3) ELSE NULL END
            WHERE order_id = #{id} AND review_decision IS NULL
            """)
    int review(@Param("id") String id, @Param("admin") String admin, @Param("decision") String decision);

    @Update("""
            UPDATE orders SET status = #{target}, next_payment_attempt_at = NULL, updated_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{id} AND status = #{source}
            """)
    int transition(@Param("id") String id, @Param("source") String source, @Param("target") String target);

    @Update("""
            UPDATE alipay_sandbox_refunds SET confirmed_at = UTC_TIMESTAMP(3), next_attempt_at = NULL
            WHERE order_id = #{id} AND confirmed_at IS NULL
            """)
    int confirm(String id);

    @Update("""
            UPDATE alipay_sandbox_refunds SET next_attempt_at = NULL
            WHERE order_id = #{id} AND attempts = #{attempts} AND confirmed_at IS NULL
            """)
    int pause(@Param("id") String id, @Param("attempts") int attempts);
}
