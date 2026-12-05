package com.example.orderservice.pojo;

import lombok.Data;
import java.time.LocalDateTime;
import java.util.List;

/** 订单实体，对应 order_db 的 orders 表，供订单服务通过 MyBatis 保存和查询订单。 */
@Data
public class Order {
    // 订单号，由订单服务生成 UUID，作为 orders 表的主键。
    private String orderId;
    // 买家 ID，用来标记这笔订单属于谁，例如 demo-001。
    private String buyerId;
    // 幂等键。同一笔下单重试时沿用原值，与 buyerId 一起防止重复建单。
    private String idempotencyKey;
    // 购买的商品编号，例如 SKU-1001。
    private String productId;
    // 下单时的商品名称。以后商品改名，历史订单仍显示这个名称。
    private String productName;
    // 下单时的商品单价，单位为分。例如 16800 表示 168 元。
    private Long unitPriceCents;
    // 本次购买的总件数，至少为 1。
    private Integer quantity;
    // 订单总金额，单位为分。合并单按明细汇总。
    private Long amountCents;
    private int itemCount = 1;
    private List<OrderLine> items;
    // 订单当前状态，例如 PENDING_STOCK（待扣库存）、PAID（已支付）。
    private String status;
    // 支付截止时间。首次进入待支付时设置为当时起 15 分钟
    private LocalDateTime expiresAt;
    // 取消原因，例如 PAYMENT_TIMEOUT（支付超时）。没有取消原因时为 null。
    private String cancelReason;
    // 订单创建时间
    private LocalDateTime createdAt;
    // 订单最后一次更新时间。修改订单状态时一并更新。
    private LocalDateTime updatedAt;
}
