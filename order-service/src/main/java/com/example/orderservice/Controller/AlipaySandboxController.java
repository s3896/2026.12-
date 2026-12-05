package com.example.orderservice.Controller;

import com.example.orderservice.Service.AlipaySandboxService;
import com.example.orderservice.pojo.OrderResponse;
import com.example.orderservice.security.MallPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
            @AuthenticationPrincipal MallPrincipal buyer,
            HttpServletRequest request, HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.start(buyer.userId(), orderId));
    }

    @PostMapping("/query")
    public ResponseEntity<OrderResponse> query(
            @PathVariable("orderId") String orderId,
            @AuthenticationPrincipal MallPrincipal buyer,
            HttpServletRequest request, HttpServletResponse response
    ) {
        OrderApiErrors.requestId(request, response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(OrderResponse.from(service.query(buyer.userId(), orderId)));
    }
}
