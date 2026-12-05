package com.example.orderservice.Controller;

import com.example.orderservice.Mapper.AdminOrderMapper;
import com.example.orderservice.pojo.PageResult;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AdminOrderController {
    private final AdminOrderMapper orders;

    public AdminOrderController(AdminOrderMapper orders) {
        this.orders = orders;
    }

    @GetMapping("/api/admin/orders")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ResponseEntity<PageResult<Row>> page(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "20") int size,
                                                 @RequestParam(defaultValue = "false") boolean refundPending) {
        if (page < 1 || size < 1 || size > 100 || (long) page * size > 10000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页参数不合法");
        }
        long total = orders.count(refundPending);
        var rows = orders.page(size, (page - 1) * size, refundPending).stream()
                .map(order -> new Row(order.getOrderId(), order.getBuyerId(), order.getAmountCents(),
                        order.getStatus(), order.getCreatedAt().toInstant(ZoneOffset.UTC)))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PageResult<>(rows, page, size, total));
    }

    public record Row(String orderId, String buyerId, long amountCents, String status, Instant createdAt) {}
}
