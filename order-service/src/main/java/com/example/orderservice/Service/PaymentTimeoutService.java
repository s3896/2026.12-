package com.example.orderservice.Service;

import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.pojo.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import java.util.UUID;

/** 自动核实、关闭超时的支付宝交易，库存回补由独立任务接手。 */
@Service
@ConditionalOnProperty(name = {"alipay.sandbox.enabled", "alipay.sandbox.order-timeout-enabled"}, havingValue = "true")
public class PaymentTimeoutService {
    private static final Logger log = LoggerFactory.getLogger(PaymentTimeoutService.class);
    private final OrderMapper orders;
    private final AlipaySandboxService payments;
    private final int batchSize;

    public PaymentTimeoutService(OrderMapper orders, AlipaySandboxService payments,
                                 @Value("${alipay.sandbox.timeout-batch-size:50}") int batchSize) {
        this.orders = orders;
        this.payments = payments;
        // 扫描条数过大时会长时间占用单个调度线程，这里限制在可预期的范围内。
        this.batchSize = Math.max(1, Math.min(500, batchSize));
    }

    @Scheduled(fixedDelayString = "${alipay.sandbox.order-timeout-delay-ms:5000}")
    public void processDueOrders() {
        for (Order order : orders.findDuePaymentClosures(batchSize)) {
            closePayment(order);
        }
    }

    private void closePayment(Order order) {
        String requestId = UUID.randomUUID().toString();
        try (var ignored = org.slf4j.MDC.putCloseable("requestId", requestId)) {
            if (orders.claimPaymentTimeoutAttempt(order.getOrderId(), order.getStatus()) == 1) {
                payments.closeExpiredPayment(order);
            }
        } catch (AlipaySandboxException e) {
            log.warn("超时关单待核实 orderId={} requestId={} code={} reason={}", order.getOrderId(), requestId, e.code(), e.getReason());
        } catch (org.springframework.beans.factory.BeanCreationException e) {
            log.error("超时查单支付组件不可用 orderId={} requestId={} cause={}", order.getOrderId(), requestId,
                    e.getMostSpecificCause().getClass().getName());
        } catch (DataAccessException | TransactionException e) {
            log.warn("超时关单的数据库处理失败 orderId={}", order.getOrderId(), e);
        } catch (RuntimeException e) {
            // 单条订单的意外异常不能让整轮扫描中断，否则后面的订单每轮都会被跳过。
            log.error("超时关单未预期异常 orderId={} requestId={}", order.getOrderId(), requestId, e);
        }
    }

}
