package com.example.orderservice.Controller;

import com.example.orderservice.Service.AlipaySandboxService;
import com.example.orderservice.pojo.OrderResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders/{orderId}/payments/alipay")
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class AlipaySandboxController {
    private final AlipaySandboxService service;

    public AlipaySandboxController(AlipaySandboxService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<AlipaySandboxService.Checkout> start(
            @PathVariable("orderId") String orderId,
            @RequestHeader(value = "X-Demo-User", required = false) String buyerId,
            HttpServletRequest request, HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.start(buyerId, orderId));
    }

    @PostMapping("/query")
    public ResponseEntity<OrderResponse> query(
            @PathVariable("orderId") String orderId,
            @RequestHeader(value = "X-Demo-User", required = false) String buyerId,
            HttpServletRequest request, HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(OrderResponse.from(service.query(buyerId, orderId)));
    }
}
