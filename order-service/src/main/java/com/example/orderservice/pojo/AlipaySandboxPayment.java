package com.example.orderservice.pojo;

import java.time.LocalDateTime;

/** 保存订单在支付宝沙箱中的支付标识、预期金额及支付确认结果。 */
public record AlipaySandboxPayment(
        String orderId,
        String outTradeNo,
        long amountCents,
        String tradeNo,
        LocalDateTime paidAt
) {
}
