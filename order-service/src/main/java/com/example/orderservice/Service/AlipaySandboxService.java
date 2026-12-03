package com.example.orderservice.Service;

import com.example.orderservice.Mapper.AlipaySandboxPaymentMapper;
import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.AlipaySandboxClient;
import com.example.orderservice.pojo.AlipaySandboxPayment;
import com.example.orderservice.pojo.Order;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 串联订单、沙箱支付记录和主动查单，最终以数据库中的订单状态响应前端。 */
@Service
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class AlipaySandboxService {
    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final AlipaySandboxPaymentMapper paymentMapper;
    private final AlipaySandboxClient alipay;
    private final TransactionTemplate transaction;

    public AlipaySandboxService(OrderService orderService, OrderMapper orderMapper,
                                AlipaySandboxPaymentMapper paymentMapper, AlipaySandboxClient alipay,
                                PlatformTransactionManager transactionManager) {
        this.orderService = orderService;
        this.orderMapper = orderMapper;
        this.paymentMapper = paymentMapper;
        this.alipay = alipay;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public Checkout start(String buyerId, String orderId) {
        Order current = orderService.getOrder(buyerId, orderId);
        String savedOrderId = current.getOrderId();
        CheckoutData data = transaction.execute(status -> {
            // 锁住订单行，为重复点击复用同一笔商户交易。
            Order order = lockOrder(buyerId, savedOrderId);
            if (!"PENDING_PAYMENT".equals(order.getStatus())) {
                throw conflict("INVALID_ORDER_STATE", "当前订单状态无法支付");
            }
            if (order.getExpiresAt() == null || !order.getExpiresAt().isAfter(orderMapper.databaseUtcNow())) {
                throw conflict("PAYMENT_EXPIRED", "订单付款时间已过");
            }
            AlipaySandboxPayment payment = paymentMapper.findByOrderId(savedOrderId);
            if (payment == null) {
                String outTradeNo = savedOrderId.replace("-", "");
                paymentMapper.insert(savedOrderId, outTradeNo, order.getAmountCents());
                payment = new AlipaySandboxPayment(savedOrderId, outTradeNo, order.getAmountCents(), null, null);
            }
            checkAmount(order, payment);
            return new CheckoutData(order, payment);
        });
        return new Checkout(savedOrderId, alipay.checkoutUrl(data.payment(), data.order().getExpiresAt()));
    }

    public Order query(String buyerId, String orderId) {
        Order order = orderService.getOrder(buyerId, orderId);
        String savedOrderId = order.getOrderId();
        AlipaySandboxPayment payment = requirePayment(savedOrderId);
        if (payment.paidAt() != null && "PAID".equals(order.getStatus())) {
            return order;
        }
        // 支付宝网络请求在事务外执行，查单超时不会占用订单行锁。
        String tradeNo = alipay.queryPaidTrade(payment);
        if (tradeNo == null) {
            return orderService.getOrder(buyerId, savedOrderId);
        }
        try {
            return transaction.execute(status -> confirm(buyerId, savedOrderId, payment, tradeNo));
        } catch (DuplicateKeyException e) {
            throw conflict("PAYMENT_CONFLICT", "支付宝交易号已绑定其他订单");
        }
    }

    private Order confirm(String buyerId, String orderId, AlipaySandboxPayment queriedPayment, String tradeNo) {
        Order order = lockOrder(buyerId, orderId);
        AlipaySandboxPayment payment = requirePayment(orderId);
        checkAmount(order, payment);
        if (!payment.outTradeNo().equals(queriedPayment.outTradeNo())
                || payment.amountCents() != queriedPayment.amountCents()) {
            throw conflict("PAYMENT_CONFLICT", "查单期间支付记录发生变化");
        }
        if (payment.paidAt() != null && tradeNo.equals(payment.tradeNo()) && "PAID".equals(order.getStatus())) {
            return order;
        }
        if (payment.paidAt() != null || !"PENDING_PAYMENT".equals(order.getStatus())) {
            throw conflict("PAYMENT_CONFLICT", "当前订单状态无法确认该交易");
        }
        // 支付流水和订单状态必须在同一个本地事务中提交。
        if (paymentMapper.confirmPaid(orderId, tradeNo) != 1 || orderMapper.markPaid(orderId) != 1) {
            throw conflict("PAYMENT_CONFLICT", "订单支付状态已发生变化，请重新查询");
        }
        return orderService.getOrder(buyerId, orderId);
    }

    private Order lockOrder(String buyerId, String orderId) {
        Order order = orderMapper.findByIdAndBuyerForUpdate(orderId, buyerId);
        if (order == null) {
            throw new AlipaySandboxException(HttpStatus.NOT_FOUND, "NOT_FOUND", "订单不存在");
        }
        return order;
    }

    private AlipaySandboxPayment requirePayment(String orderId) {
        AlipaySandboxPayment payment = paymentMapper.findByOrderId(orderId);
        if (payment == null) {
            throw conflict("PAYMENT_NOT_STARTED", "请先发起支付宝沙箱支付");
        }
        return payment;
    }

    private static void checkAmount(Order order, AlipaySandboxPayment payment) {
        if (payment.amountCents() != order.getAmountCents() || payment.amountCents() <= 0) {
            throw conflict("PAYMENT_CONFLICT", "沙箱支付记录与订单金额不一致");
        }
    }

    private static AlipaySandboxException conflict(String code, String message) {
        return new AlipaySandboxException(HttpStatus.CONFLICT, code, message);
    }

    public record Checkout(String orderId, String paymentUrl) {}

    private record CheckoutData(Order order, AlipaySandboxPayment payment) {}
}
