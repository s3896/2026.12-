package com.example.orderservice.Service;

import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.InventoryClient;
import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.OrderLine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.List;

@Service
public class StockReservationService {
    private static final Logger log = LoggerFactory.getLogger(StockReservationService.class);
    private final OrderMapper orders;
    private final InventoryClient inventory;
    private final int releaseBatchSize;

    public StockReservationService(OrderMapper orders, InventoryClient inventory,
                                   @Value("${inventory.release-batch-size:50}") int releaseBatchSize) {
        this.orders = orders;
        this.inventory = inventory;
        // 回补积压时调大批量要同步评估库存服务的并发承受能力。
        this.releaseBatchSize = Math.max(1, Math.min(500, releaseBatchSize));
    }

    public Order process(Order order, String requestId) {
        String orderId = order.getOrderId();
        try {
            // 认领、HTTP 调用和状态更新各自执行，HTTP 等待不占用订单库事务。
            if (orders.claimStockAttempt(orderId) == 1) {
                var result = order.getItemCount() == 1 ? inventory.deduct(order, requestId)
                        : inventory.deductBatch(orderId, itemsFor(order), requestId);
                switch (result) {
                    case DEDUCTED, OUT_OF_STOCK -> {
                        if (orders.completeStockAttempt(orderId, result == InventoryClient.StockResult.DEDUCTED) == 1) {
                            log.info("库存扣减已确认 orderId={} result={} requestId={}", orderId, result, requestId);
                        }
                    }
                    default -> markReview(order, result, requestId);
                }
            }
            Order current = orders.findByIdAndBuyer(orderId, order.getBuyerId());
            return current == null ? order : current;
        } catch (DataAccessException e) {
            log.warn("订单库存状态暂未确认 orderId={} requestId={}", orderId, requestId, e);
            return order;
        }
    }

    private void markReview(Order order, InventoryClient.StockResult result, String requestId) {
        if (result.needsReview() && orders.markInventoryReview(order.getOrderId(), order.getStatus(), result.name()) == 1) {
            log.error("库存操作需人工核对 orderId={} status={} code={} requestId={}",
                    order.getOrderId(), order.getStatus(), result, requestId);
        }
    }

    private List<OrderLine> itemsFor(Order order) {
        var items = orders.findItems(order.getOrderId());
        if (items.size() != order.getItemCount()) throw new IllegalStateException("订单商品明细数量不完整");
        return items;
    }

    // 这里处理的是已经确认可以释放的订单，与支付开关、密钥和查单无关。
    @Scheduled(fixedDelayString = "${inventory.release-recovery-delay-ms:5000}")
    public void recoverReleases() {
        for (Order order : orders.findDueStockReleases(releaseBatchSize)) {
            String orderId = order.getOrderId();
            String requestId = UUID.randomUUID().toString();
            try {
                if (orders.claimPaymentTimeoutAttempt(orderId, order.getStatus()) != 1) {
                    continue;
                }
                var result = order.getItemCount() == 1 ? inventory.release(order, requestId)
                        : inventory.releaseBatch(orderId, itemsFor(order), requestId);
                if (result == InventoryClient.StockResult.RELEASED) {
                    if (orders.completeStockRelease(orderId) == 1) {
                        log.info("订单库存已回补 orderId={} requestId={}", orderId, requestId);
                    }
                } else {
                    markReview(order, result, requestId);
                }
            } catch (DataAccessException e) {
                log.warn("订单回补状态暂未确认 orderId={} requestId={}", orderId, requestId, e);
            } catch (RuntimeException e) {
                // 一条订单出错不能中断整轮回补，否则后面的订单会一直排队。
                log.error("订单回补未预期异常 orderId={} requestId={}", orderId, requestId, e);
            }
        }
    }

    @Scheduled(fixedDelayString = "${inventory.stock-recovery-delay-ms:2000}")
    public void recover() {
        for (Order order : orders.findDueStockOrders()) {
            String requestId = UUID.randomUUID().toString();
            try {
                process(order, requestId);
            } catch (RuntimeException e) {
                log.error("库存扣减恢复未预期异常 orderId={} requestId={}", order.getOrderId(), requestId, e);
            }
        }
    }
}
