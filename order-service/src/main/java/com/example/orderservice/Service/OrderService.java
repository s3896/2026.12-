package com.example.orderservice.Service;

import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.InventoryClient;
import com.example.orderservice.pojo.CreateOrderRequest;
import com.example.orderservice.pojo.CreateOrderResult;
import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.PageResult;
import com.example.orderservice.pojo.ProductSnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class OrderService {
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private InventoryClient inventoryClient;
    @Autowired
    private StockReservationService stockReservationService;
//负责判断：这次请求该返回一笔旧订单，还是查价、建一笔新订单并扣库存。
    public CreateOrderResult createOrder(
            String buyerId,
            String idempotencyKey,
            CreateOrderRequest request,
            String requestId
    ) {
        validateBuyer(buyerId);

        if (!validText(idempotencyKey, 128)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "幂等键必须填写，最多 128 个字符");
        }

        if (!validText(request.productId(), 128)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "商品编号必须填写，最多 128 个字符");
        }

        Integer quantity = request.quantity();
        if (quantity == null || quantity < 1) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "购买数量至少为 1");
        }
//     检查有没有同一笔订单
        Order existingOrder = orderMapper.findByBuyerAndIdempotencyKey(
                buyerId, idempotencyKey
        );

        if (existingOrder != null) {
            return replay(existingOrder, request);
        }
        // 查不到旧订单，才执行下面的查价
        ProductSnapshot product = inventoryClient.getProduct(request.productId(), requestId);

        long amountCents;
        try {
            amountCents = Math.multiplyExact(product.priceCents(), quantity.longValue());
        } catch (ArithmeticException e) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "订单金额超出范围", e);
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        Order order = new Order();
        order.setOrderId(UUID.randomUUID().toString());
        order.setBuyerId(buyerId);
        order.setIdempotencyKey(idempotencyKey);
        order.setProductId(request.productId());
        order.setProductName(product.name());
        order.setUnitPriceCents(product.priceCents());
        order.setQuantity(quantity);
        order.setAmountCents(amountCents);
        order.setStatus("PENDING_STOCK");
        order.setCreatedAt(now);
        order.setUpdatedAt(now);

        try {
            orderMapper.insert(order);
        } catch (DuplicateKeyException e) {
            // 两个请求都查不到旧单时，由唯一索引决定哪一条插入成功。
            Order savedOrder = orderMapper.findByBuyerAndIdempotencyKey(buyerId, idempotencyKey);
            if (savedOrder == null) {
                throw e;
            }
            return replay(savedOrder, request);
        }
        return new CreateOrderResult(stockReservationService.process(order, requestId), true);
    }
//查询订单详情
    public Order getOrder(String buyerId, String orderId) {
        validateBuyer(buyerId);
        if (!validText(orderId, 128)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单号不合法");
        }
        Order order = orderMapper.findByIdAndBuyer(orderId, buyerId);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        }
        return order;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Order> listOrders(String buyerId, int page, int size) {
        validateBuyer(buyerId);
        if (page < 1 || size < 1 || size > 100 || (long) page * size > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页参数不合法");
        }

        // 先跳过前面几页，再取当前页。总数与列表按同一个买家查询。
        int offset = (page - 1) * size;
        long total = orderMapper.countByBuyer(buyerId);
        List<Order> items = orderMapper.findPageByBuyer(buyerId, size, offset);
        return new PageResult<>(items, page, size, total);
    }

    private void validateBuyer(String buyerId) {
        if (buyerId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少 X-Demo-User 请求头");
        }
        if (!buyerId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "买家标识格式不正确");
        }
    }
//  处理重复下单请求的方法
    private CreateOrderResult replay(Order order, CreateOrderRequest request) {
        boolean sameProduct = request.productId().equals(order.getProductId());
        boolean sameQuantity = request.quantity().equals(order.getQuantity());
        if (!sameProduct || !sameQuantity) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "同一个幂等键已用于不同的下单参数");
        }
        return new CreateOrderResult(order, false);
    }

    private boolean validText(String value, int maxLength) {
        return value != null
                && !value.isBlank()
                && value.codePointCount(0, value.length()) <= maxLength;
    }
}
