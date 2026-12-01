package com.example.orderservice.Service;

import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.InventoryClient;
import com.example.orderservice.pojo.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class StockReservationService {
    private static final Logger log = LoggerFactory.getLogger(StockReservationService.class);
    private final OrderMapper orders;
    private final InventoryClient inventory;

    public StockReservationService(OrderMapper orders, InventoryClient inventory) {
        this.orders = orders;
        this.inventory = inventory;
    }

    public Order process(Order order, String requestId) {
        String orderId = order.getOrderId();
        try {
            // 认领、HTTP 调用和状态更新各自执行，HTTP 等待不占用订单库事务。
            if (orders.claimStockAttempt(orderId) == 1) {
                var result = inventory.deduct(order, requestId);
                if (result != InventoryClient.StockResult.UNKNOWN) {
                    orders.completeStockAttempt(orderId, result == InventoryClient.StockResult.DEDUCTED);
                    log.info("库存扣减已确认 orderId={} result={} requestId={}", orderId, result, requestId);
                }
            }
            Order current = orders.findByIdAndBuyer(orderId, order.getBuyerId());
            return current == null ? order : current;
        } catch (DataAccessException e) {
            log.warn("订单库存状态暂未确认 orderId={} requestId={}", orderId, requestId, e);
            return order;
        }
    }

    @Scheduled(fixedDelayString = "${inventory.stock-recovery-delay-ms:2000}")
    public void recover() {
        for (Order order : orders.findDueStockOrders()) {
            process(order, UUID.randomUUID().toString());
        }
    }
}
