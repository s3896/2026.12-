package com.example.orderservice.Service;

import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 单个订单服务实例的手动查单额度。只对已验证归属、确实需要访问支付宝的订单计数。 */
final class PaymentQueryLimit {
    private static final long WINDOW = Duration.ofSeconds(4).toNanos();
    private final Map<String, Long> recent = new HashMap<>();
    private final Set<String> running = new HashSet<>();

    synchronized void enter(String orderId, long now) {
        recent.values().removeIf(start -> now - start >= WINDOW);
        if (recent.containsKey(orderId) || running.contains(orderId)
                || recent.size() >= 64 || running.size() >= 16) {
            throw new AlipaySandboxException(HttpStatus.TOO_MANY_REQUESTS,
                    "PAYMENT_QUERY_LIMIT", "查单请求较频繁，请稍后再试");
        }
        recent.put(orderId, now);
        running.add(orderId);
    }

    synchronized void leave(String orderId) {
        running.remove(orderId);
    }
}
