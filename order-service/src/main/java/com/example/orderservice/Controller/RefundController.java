package com.example.orderservice.Controller;

import com.example.orderservice.Service.RefundService;
import com.example.orderservice.pojo.OrderResponse;
import com.example.orderservice.security.MallPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class RefundController {
    private final RefundService refunds;

    public RefundController(RefundService refunds) {
        this.refunds = refunds;
    }

    @PostMapping("/api/orders/{orderId}/payments/alipay/refund")
    public ResponseEntity<OrderResponse> request(@PathVariable String orderId,
            @AuthenticationPrincipal MallPrincipal buyer) {
        var order = refunds.request(buyer.userId(), orderId);
        int status = switch (order.getStatus()) {
            case "REFUNDED", "REFUND_REVIEW", "REFUND_REJECTED" -> 200;
            default -> 202;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(OrderResponse.from(order));
    }

    @PostMapping("/api/admin/orders/{orderId}/refund-review")
    public ResponseEntity<OrderResponse> review(@PathVariable String orderId, @RequestBody ReviewRequest body,
            @AuthenticationPrincipal MallPrincipal admin) {
        var order = refunds.review(admin.userId(), orderId, body.decision());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(OrderResponse.from(order));
    }

    public record ReviewRequest(String decision) {}
}
