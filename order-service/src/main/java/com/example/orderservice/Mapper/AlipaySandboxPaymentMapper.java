package com.example.orderservice.Mapper;

import com.example.orderservice.pojo.AlipaySandboxPayment;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AlipaySandboxPaymentMapper {

    @Select("""
            SELECT order_id, out_trade_no, amount_cents, trade_no, paid_at
            FROM alipay_sandbox_payments
            WHERE order_id = #{orderId}
            """)
    AlipaySandboxPayment findByOrderId(@Param("orderId") String orderId);

    @Select("""
            SELECT order_id, out_trade_no, amount_cents, trade_no, paid_at
            FROM alipay_sandbox_payments WHERE out_trade_no = #{outTradeNo}
            """)
    AlipaySandboxPayment findByOutTradeNo(@Param("outTradeNo") String outTradeNo);

    @Insert("""
            INSERT INTO alipay_sandbox_payments (order_id, out_trade_no, amount_cents, created_at)
            VALUES (#{orderId}, #{outTradeNo}, #{amountCents}, UTC_TIMESTAMP(3))
            """)
    void insert(@Param("orderId") String orderId, @Param("outTradeNo") String outTradeNo,
                @Param("amountCents") long amountCents);

    @Update("""
            UPDATE alipay_sandbox_payments
            SET trade_no = #{tradeNo}, paid_at = UTC_TIMESTAMP(3)
            WHERE order_id = #{orderId} AND paid_at IS NULL
            """)
    int confirmPaid(@Param("orderId") String orderId, @Param("tradeNo") String tradeNo);
}
