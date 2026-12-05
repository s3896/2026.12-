package com.example.orderservice.Service;

import com.example.orderservice.Mapper.AlipaySandboxPaymentMapper;
import com.example.orderservice.Mapper.RefundMapper;
import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.AlipaySandboxClient;
import com.example.orderservice.pojo.AlipaySandboxPayment;
import com.example.orderservice.pojo.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class RefundService {
    private static final Logger log = LoggerFactory.getLogger(RefundService.class);
    private final OrderService orderService;
    private final OrderMapper orders;
    private final AlipaySandboxPaymentMapper payments;
    private final RefundMapper refunds;
    private final AlipaySandboxClient alipay;
    private final TransactionTemplate tx;

    public RefundService(OrderService orderService, OrderMapper orders, AlipaySandboxPaymentMapper payments,
                         RefundMapper refunds, @Lazy AlipaySandboxClient alipay, PlatformTransactionManager manager) {
        this.orderService = orderService;
        this.orders = orders;
        this.payments = payments;
        this.refunds = refunds;
        this.alipay = alipay;
        this.tx = new TransactionTemplate(manager);
    }

    public Order request(String buyer, String id) {
        // 沿用订单详情的买家校验，先验证归属，再锁行决定能否创建退款流水。
        String orderId = orderService.getOrder(buyer, id).getOrderId();
        return tx.execute(status -> {
            Order order = orders.findByIdAndBuyerForUpdate(orderId, buyer);
            if (order.getStatus().startsWith("REFUND")) return order;
            if (!"PAID".equals(order.getStatus())) {
                throw new AlipaySandboxException(HttpStatus.CONFLICT, "ORDER_NOT_REFUNDABLE", "只有已支付订单可以退款");
            }
            var payment = payments.findByOrderId(orderId);
            checkPayment(payment, order.getAmountCents());
            refunds.insert(orderId, "R" + orderId.replace("-", ""), payment.amountCents());
            if (refunds.transition(orderId, "PAID", "REFUND_PENDING") != 1) {
                throw new IllegalStateException("创建退款时订单状态发生变化");
            }
            return orders.findByIdAndBuyer(orderId, buyer);
        });
    }

    public Order review(String admin, String orderId, String decision) {
        boolean approved = "APPROVED".equals(decision);
        if (!approved && !"REJECTED".equals(decision)) {
            throw new AlipaySandboxException(HttpStatus.BAD_REQUEST, "INVALID_REFUND_DECISION", "请选择通过或驳回退款");
        }
        return tx.execute(status -> {
            // 与买家申请沿用同一把订单行锁。两个管理员同时审核时，只有第一笔决定生效。
            Order order = orders.findByIdForUpdate(orderId);
            if (order == null) {
                throw new AlipaySandboxException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "订单不存在");
            }
            var refund = refunds.find(orderId);
            if (refund != null && decision.equals(refund.reviewDecision())) return order;
            if (refund == null || !"REFUND_PENDING".equals(order.getStatus())) {
                throw new AlipaySandboxException(HttpStatus.CONFLICT, "REFUND_NOT_PENDING", "该订单没有待审核的退款申请");
            }
            if (approved) checkPayment(payments.findByOrderId(orderId), refund.amountCents());
            String target = approved ? "REFUNDING" : "REFUND_REJECTED";
            // 审核结果和任务入队在同一事务提交。审核通过之前，退款任务没有可执行时间。
            if (refunds.review(orderId, admin, decision) != 1
                    || refunds.transition(orderId, "REFUND_PENDING", target) != 1) {
                throw new IllegalStateException("退款审核状态发生变化");
            }
            return orders.findByIdAndBuyer(orderId, order.getBuyerId());
        });
    }

    @Scheduled(fixedDelayString = "${alipay.sandbox.refund-delay-ms:5000}")
    public void processDue() {
        for (String id : refunds.due()) {
            try {
                process(id);
            } catch (RuntimeException e) {
                log.error("退款任务异常 orderId={}", id, e);
            }
        }
    }

    private void process(String id) {
        if (refunds.claim(id) != 1) return;
        var refund = refunds.find(id);
        try {
            var payment = payments.findByOrderId(id);
            checkPayment(payment, refund.amountCents());
            // 上轮可能已退钱、但未落库。重试先查退款，仍未确认时沿用原退款单号提交。
            boolean confirmed = refund.attempts() > 1 && alipay.queryRefund(payment, refund.outRequestNo());
            // 升级前已尝试过的流水只允许核对原退款结果。新发起退款必须有管理员通过记录。
            if (!confirmed && "APPROVED".equals(refund.reviewDecision())) {
                confirmed = alipay.refund(payment, refund.outRequestNo());
            }
            if (confirmed) {
                tx.executeWithoutResult(status -> {
                    if (refunds.transition(id, "REFUNDING", "REFUND_RELEASE") == 1 && refunds.confirm(id) != 1) {
                        throw new IllegalStateException("写入退款确认时间失败");
                    }
                });
                return;
            }
        } catch (AlipaySandboxException e) {
            log.warn("退款结果待核实 orderId={} code={}", id, e.code());
        }
        // 持续无法核实的退款保留原流水，停止自动请求，等待人工对账。
        if (refund.attempts() >= 8) {
            tx.executeWithoutResult(status -> {
                if (refunds.transition(id, "REFUNDING", "REFUND_REVIEW") == 1
                        && refunds.pause(id, refund.attempts()) != 1) {
                    throw new IllegalStateException("暂停退款时认领已变化");
                }
            });
            log.warn("退款需要人工核对 orderId={} outRequestNo={}", id, refund.outRequestNo());
        }
    }

    private static void checkPayment(AlipaySandboxPayment payment, long amount) {
        if (payment == null || payment.paidAt() == null || payment.tradeNo() == null
                || amount <= 0 || payment.amountCents() != amount) {
            throw new AlipaySandboxException(HttpStatus.CONFLICT, "PAYMENT_CONFLICT", "原支付流水与退款金额需要核对");
        }
    }
}
