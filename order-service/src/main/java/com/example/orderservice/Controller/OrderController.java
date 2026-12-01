package com.example.orderservice.Controller;

import java.util.Map;

import com.example.orderservice.Service.OrderService;
import com.example.orderservice.pojo.CreateOrderRequest;
import com.example.orderservice.pojo.CreateOrderResult;
import com.example.orderservice.pojo.OrderResponse;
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
            @RequestHeader(value = "X-Demo-User", required = false) String buyerId,
//           一笔下单操作的标识，用来防止重试时重复创建订单
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
//           把请求体转成CreateOrderRequest类型交给request
            @RequestBody CreateOrderRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        String requestId = OrderApiErrors.requestId(httpRequest, httpResponse);
        CreateOrderResult result = orderService.createOrder(buyerId, idempotencyKey, request, requestId);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(OrderResponse.from(result.order()));
    }

    @GetMapping("/{orderId}")
    public OrderResponse getOrder(
            @PathVariable("orderId") String orderId,
            @RequestHeader(value = "X-Demo-User", required = false) String buyerId,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        return OrderResponse.from(orderService.getOrder(buyerId, orderId));
    }
}
