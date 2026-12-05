package com.example.orderservice.Service;

import com.example.orderservice.Mapper.AlipaySandboxPaymentMapper;
import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.AlipaySandboxClient;
import com.example.orderservice.pojo.AlipaySandboxPayment;
import com.example.orderservice.pojo.Order;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;

/** 串联订单、沙箱支付记录和主动查单，最终以数据库中的订单状态响应前端。 */
@Service
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class AlipaySandboxService {
    private static final Logger log = LoggerFactory.getLogger(AlipaySandboxService.class);
    private final PaymentQueryLimit queries = new PaymentQueryLimit();
    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final AlipaySandboxPaymentMapper paymentMapper;
    private final AlipaySandboxClient alipay;
    private final TransactionTemplate transaction;

    public AlipaySandboxService(OrderService orderService, OrderMapper orderMapper,
                                AlipaySandboxPaymentMapper paymentMapper, @Lazy AlipaySandboxClient alipay,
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
        return transaction.execute(status -> {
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
            // pageExecute 在本机签名。签名失败时一起回滚新建支付记录，不会留下无法关单的空交易。
            return new Checkout(savedOrderId, alipay.checkoutUrl(payment, order.getExpiresAt()));
        });
    }

    public Order query(String buyerId, String orderId) {
        Order order = orderService.getOrder(buyerId, orderId);
        String savedOrderId = order.getOrderId();
        AlipaySandboxPayment payment = requirePayment(savedOrderId);
        if (payment.paidAt() != null && paymentRecorded(order)) {
            return order;
        }
        // 支付宝网络请求在事务外执行，查单超时不会占用订单行锁。
        queries.enter(savedOrderId, System.nanoTime());
        try {
            String tradeNo = alipay.queryPaidTrade(payment);
            if (tradeNo == null) {
                return orderService.getOrder(buyerId, savedOrderId);
            }
            return confirmPaid(buyerId, savedOrderId, payment, tradeNo);
        } finally {
            queries.leave(savedOrderId);
        }
    }

    void closeExpiredPayment(Order order) {
        // 和发起支付锁同一行。锁内未发现支付记录，表示从未给这笔订单签发过链接。
        AlipaySandboxPayment payment = transaction.execute(status -> {
            Order current = lockOrder(order.getBuyerId(), order.getOrderId());
            if (!"PENDING_PAYMENT".equals(current.getStatus()) || current.getExpiresAt() == null
                    || current.getExpiresAt().isAfter(orderMapper.databaseUtcNow())) {
                return null;
            }
            var saved = paymentMapper.findByOrderId(current.getOrderId());
            if (saved == null && orderMapper.markPendingRelease(current.getOrderId()) != 1) {
                throw conflict("PAYMENT_CONFLICT", "超时处理期间订单状态发生变化");
            }
            return saved;
        });
        if (payment == null) {
            return;
        }
        checkAmount(order, payment);
        if (payment.paidAt() != null || payment.tradeNo() != null) {
            // 买家查单可能已经抢先确认到账，交给数据库里的已支付状态。
            return;
        }
        // 网络调用和 3.2 查单一样放在事务外，避免等待支付宝时持有订单行锁。
        var result = alipay.queryTrade(payment);
        switch (result.state()) {
            case PAID -> confirmPaid(order.getBuyerId(), order.getOrderId(), payment, result.tradeNo());
            case WAITING_PAYMENT -> {
                alipay.closeUnpaidTrade(payment, result.tradeNo());
                // 留下关单回执的关键标识，便于核对远端成功但本地提交失败的订单。
                log.info("支付宝已确认关单 orderId={} outTradeNo={} tradeNo={} requestId={}",
                        order.getOrderId(), payment.outTradeNo(), result.tradeNo(), MDC.get("requestId"));
                recordPaymentReadyForRelease(order, payment);
            }
            // 所有沙箱链接均携带本单的绝对付款期限。到期后匹配的已验签查无交易结果可直接回补。
            // CLOSED 也可能是已全额退款。只有本地还未入账的订单才会进入回补。
            case NOT_FOUND, CLOSED -> {
                log.info("超时支付已核对 orderId={} outTradeNo={} state={} requestId={}",
                        order.getOrderId(), payment.outTradeNo(), result.state(), MDC.get("requestId"));
                recordPaymentReadyForRelease(order, payment);
            }
        }
    }

    private void recordPaymentReadyForRelease(Order candidate, AlipaySandboxPayment checkedPayment) {
        transaction.executeWithoutResult(status -> {
            String orderId = candidate.getOrderId();
            Order current = lockOrder(candidate.getBuyerId(), orderId);
            AlipaySandboxPayment payment = requirePayment(orderId);
            checkQueriedPayment(current, payment, checkedPayment);
            // 确认同一笔支付记录仍未到账，持久化待回补，提交后才允许调用库存服务。
            if (!"PENDING_PAYMENT".equals(current.getStatus()) || payment.paidAt() != null
                    || payment.tradeNo() != null
                    || orderMapper.markPendingRelease(orderId) != 1) {
                throw conflict("PAYMENT_CONFLICT", "关单期间订单状态发生变化");
            }
        });
    }

    public boolean receiveNotification(Map<String, String> fields) {
        if (!alipay.verifyNotification(fields)) {
            return false;
        }
        String merchantNo = fields.get("out_trade_no");
        String tradeNo = fields.get("trade_no");
        if (merchantNo == null || !merchantNo.matches("[a-zA-Z0-9_-]{1,64}")
                || tradeNo == null || !tradeNo.matches("[0-9]{1,64}")) {
            return false;
        }
        var payment = paymentMapper.findByOutTradeNo(merchantNo);
        if (payment == null || !merchantNo.equals(payment.outTradeNo())
                || !AlipaySandboxClient.matchesAmount(payment, fields.get("total_amount"))) {
            return false;
        }
        String state = fields.get("trade_status");
        if ("WAIT_BUYER_PAY".equals(state) || "TRADE_CLOSED".equals(state)) {
            // 通知本身不能证明某次关单成功；仍由超时任务核对并决定是否回补。
            return true;
        }
        if (!"TRADE_SUCCESS".equals(state) && !"TRADE_FINISHED".equals(state)) {
            return false;
        }
        String buyerId = orderMapper.findBuyerByOutTradeNo(merchantNo);
        if (buyerId == null) {
            return false;
        }
        confirmPaid(buyerId, payment.orderId(), payment, tradeNo);
        return true;
    }

    private Order confirmPaid(String buyerId, String orderId, AlipaySandboxPayment payment, String tradeNo) {
        try {
            return transaction.execute(status -> confirm(buyerId, orderId, payment, tradeNo));
        } catch (DuplicateKeyException e) {
            throw conflict("PAYMENT_CONFLICT", "支付宝交易号已绑定其他订单");
        }
    }

    private Order confirm(String buyerId, String orderId, AlipaySandboxPayment queriedPayment, String tradeNo) {
        Order order = lockOrder(buyerId, orderId);
        AlipaySandboxPayment payment = requirePayment(orderId);
        checkQueriedPayment(order, payment, queriedPayment);
        if (payment.paidAt() != null && tradeNo.equals(payment.tradeNo()) && paymentRecorded(order)) {
            return order;
        }
        if (payment.paidAt() != null || !"PENDING_PAYMENT".equals(order.getStatus())) {
            throw conflict("PAYMENT_CONFLICT", "当前订单状态无法确认该交易");
        }
        // 支付流水和订单状态必须在同一个本地事务中提交。
        if (paymentMapper.confirmPaid(orderId, tradeNo) != 1 || orderMapper.markPaid(orderId) != 1) {
            throw conflict("PAYMENT_CONFLICT", "订单支付状态已发生变化，请重新查询");
        }
        // 事务提交后再写成功日志；重复通知在前面的幂等分支返回。
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        log.info("支付已入账 orderId={} outTradeNo={} tradeNo={} amountCents={} requestId={}",
                                orderId, payment.outTradeNo(), tradeNo, payment.amountCents(), MDC.get("requestId"));
                    }
                });
        return orderService.getOrder(buyerId, orderId);
    }

    // 原支付事实在退款后仍然成立，延迟的支付通知也要能幂等应答。
    private static boolean paymentRecorded(Order order) {
        return "PAID".equals(order.getStatus()) || order.getStatus().startsWith("REFUND");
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

    private static void checkQueriedPayment(Order order, AlipaySandboxPayment payment,
                                            AlipaySandboxPayment queriedPayment) {
        checkAmount(order, payment);
        if (!payment.outTradeNo().equals(queriedPayment.outTradeNo())
                || payment.amountCents() != queriedPayment.amountCents()) {
            throw conflict("PAYMENT_CONFLICT", "支付宝请求期间支付记录发生变化");
        }
    }

    private static AlipaySandboxException conflict(String code, String message) {
        return new AlipaySandboxException(HttpStatus.CONFLICT, code, message);
    }

    public record Checkout(String orderId, String paymentUrl) {}
}
