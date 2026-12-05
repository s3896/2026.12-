package com.example.orderservice.Controller;

import java.util.List;
import java.util.Map;

import com.example.orderservice.Service.OrderService;
import com.example.orderservice.pojo.CreateOrderRequest;
import com.example.orderservice.pojo.CreateOrderResult;
import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.OrderResponse;
import com.example.orderservice.security.MallPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.orderservice.pojo.PageResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    @Autowired
    private OrderService orderService;

    @GetMapping("/ping")
    public Map<String, String> ping() {
        return Map.of("service", "order-service", "status", "ok");
    }

    @PostMapping
    public ResponseEntity<OrderResponse> createOrder(
            @AuthenticationPrincipal MallPrincipal buyer,
//           一笔下单操作的标识，用来防止重试时重复创建订单
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
//           把请求体转成CreateOrderRequest类型交给request
            @RequestBody CreateOrderRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
//        requestId 用来追踪一次http请求
        String requestId = OrderApiErrors.requestId(httpRequest, httpResponse);
        CreateOrderResult result = orderService.createOrder(buyer.userId(), idempotencyKey, request, requestId);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(OrderResponse.from(result.order()));
    }

    @GetMapping
    public PageResult<OrderResponse> listOrders(
            @AuthenticationPrincipal MallPrincipal buyer,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "refundOnly", defaultValue = "false") boolean refundOnly,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        PageResult<Order> result = orderService.listOrders(buyer.userId(), page, size, refundOnly);
        List<OrderResponse> items = result.items().stream()
                .map(OrderResponse::from)
                .toList();
        return new PageResult<>(items, result.page(), result.size(), result.total());
    }

    @GetMapping("/{orderId}")
    public OrderResponse getOrder(
            @PathVariable("orderId") String orderId,
            @AuthenticationPrincipal MallPrincipal buyer,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        return OrderResponse.from(orderService.getOrder(buyer.userId(), orderId));
    }
}
