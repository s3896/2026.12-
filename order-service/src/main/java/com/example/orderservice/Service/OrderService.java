package com.example.orderservice.Service;

import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.client.InventoryClient;
import com.example.orderservice.pojo.CreateOrderRequest;
import com.example.orderservice.pojo.CreateOrderResult;
import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.OrderLine;
import com.example.orderservice.pojo.PageResult;
import com.example.orderservice.pojo.ProductSnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.UUID;

@Service
public class OrderService {
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private InventoryClient inventoryClient;
    @Autowired
    private StockReservationService stockReservationService;
    @Autowired
    private TransactionTemplate transactions;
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

        var requested = normalize(request.items());
//     检查有没有同一笔订单
        Order existingOrder = orderMapper.findByBuyerAndIdempotencyKey(
                buyerId, idempotencyKey
        );

        if (existingOrder != null) {
            return replay(existingOrder, requested);
        }
        // 查不到旧订单，才执行下面的查价
        var items = new ArrayList<OrderLine>();
        long amountCents = 0;
        int quantity = 0;
        try {
            for (var item : requested) {
                ProductSnapshot product = inventoryClient.getProduct(item.productId(), requestId);
                items.add(new OrderLine(item.productId(), product.name(), product.priceCents(), item.quantity()));
                quantity = Math.addExact(quantity, item.quantity());
                amountCents = Math.addExact(amountCents, Math.multiplyExact(product.priceCents(), (long) item.quantity()));
            }
        } catch (ArithmeticException e) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "订单件数或金额超出范围", e);
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        Order order = new Order();
        order.setOrderId(UUID.randomUUID().toString());
        order.setBuyerId(buyerId);
        order.setIdempotencyKey(idempotencyKey);
        OrderLine first = items.get(0);
        order.setProductId(first.productId());
        order.setItemCount(items.size());
        order.setProductName(items.size() == 1 ? first.productName() : first.productName() + " 等 " + items.size() + " 种商品");
        order.setUnitPriceCents(items.size() == 1 ? first.unitPriceCents() : 0L);
        order.setQuantity(quantity);
        order.setAmountCents(amountCents);
        order.setStatus("PENDING_STOCK");
        order.setCreatedAt(now);
        order.setUpdatedAt(now);

        try {
            // 主单和价格明细必须同时提交。库存 HTTP 请求在事务提交后再发。
            transactions.executeWithoutResult(status -> {
                orderMapper.insert(order);
                if (items.size() > 1) {
                    for (OrderLine item : items) orderMapper.insertItem(order.getOrderId(), item);
                }
            });
        } catch (DuplicateKeyException e) {
            // 两个请求都查不到旧单时，由唯一索引决定哪一条插入成功。
            Order savedOrder = orderMapper.findByBuyerAndIdempotencyKey(buyerId, idempotencyKey);
            if (savedOrder == null) {
                throw e;
            }
            return replay(savedOrder, requested);
        }
        return new CreateOrderResult(withItems(stockReservationService.process(order, requestId)), true);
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
        return withItems(order);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Order> listOrders(String buyerId, int page, int size, boolean refundOnly) {
        validateBuyer(buyerId);
        if (page < 1 || size < 1 || size > 100 || (long) page * size > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页参数不合法");
        }

        // 总数和列表使用相同的买家与售后筛选条件，避免分页出现空洞。
        int offset = (page - 1) * size;
        long total = orderMapper.countByBuyer(buyerId, refundOnly);
        List<Order> items = orderMapper.findPageByBuyer(buyerId, size, offset, refundOnly);
        return new PageResult<>(items, page, size, total);
    }

    private void validateBuyer(String buyerId) {
        if (buyerId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        if (!buyerId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "买家标识格式不正确");
        }
    }
//  处理重复下单请求的方法
    private CreateOrderResult replay(Order order, List<CreateOrderRequest.Line> requested) {
        withItems(order);
        List<CreateOrderRequest.Line> saved = order.getItemCount() == 1
                ? List.of(new CreateOrderRequest.Line(order.getProductId(), order.getQuantity()))
                : order.getItems().stream()
                    .map(item -> new CreateOrderRequest.Line(item.productId(), item.quantity()))
                    .sorted(Comparator.comparing(CreateOrderRequest.Line::productId)).toList();
        if (!saved.equals(requested)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "同一个幂等键已用于不同的下单参数");
        }
        return new CreateOrderResult(order, false);
    }

    private Order withItems(Order order) {
        if (order.getItemCount() > 1) order.setItems(orderMapper.findItems(order.getOrderId()));
        return order;
    }

    private List<CreateOrderRequest.Line> normalize(List<CreateOrderRequest.Line> items) {
        var products = new HashSet<String>();
        for (var item : items) {
            if (!validText(item.productId(), 128) || item.quantity() < 1 || !products.add(item.productId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品编号或件数不正确，购物车商品不能重复");
            }
        }
        return items.stream().sorted(Comparator.comparing(CreateOrderRequest.Line::productId)).toList();
    }

    private boolean validText(String value, int maxLength) {
        return value != null
                && !value.isBlank()
                && value.codePointCount(0, value.length()) <= maxLength;
    }
}
