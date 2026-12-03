package com.example.inventoryservice.Controller;

import com.example.inventoryservice.Service.InventoryDeductionService;
import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

@RestController
public class InventoryDeductionController {
    private final InventoryDeductionService service;

    public InventoryDeductionController(InventoryDeductionService service) {
        this.service = service;
    }

    @PostMapping("/internal/inventory/deductions")
    public ResponseEntity<?> deduct(@RequestBody Command command, HttpServletRequest request,
                                    HttpServletResponse response) {
        String requestId = InventoryApiErrors.requestId(request, response);
        validateCommand(command);

        var outcome = service.deduct(command.orderId(), command.productId(), command.quantity());
        if (outcome == InventoryDeductionService.Outcome.OUT_OF_STOCK) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new InventoryApiErrors.ErrorBody("OUT_OF_STOCK", "可售库存不足", requestId));
        }
        return ResponseEntity.ok(
                new Receipt(command.orderId(), command.productId(), command.quantity(), outcome.name()));
    }

    @PostMapping("/internal/inventory/releases")
    public ResponseEntity<?> release(@RequestBody Command command, HttpServletRequest request,
                                     HttpServletResponse response) {
        String requestId = InventoryApiErrors.requestId(request, response);
        validateCommand(command);

        var outcome = service.release(command.orderId(), command.productId(), command.quantity());
        if (outcome == InventoryDeductionService.ReleaseOutcome.NO_DEDUCTION) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new InventoryApiErrors.ErrorBody("NO_DEDUCTION", "没有成功的原扣减流水", requestId));
        }
        return ResponseEntity.ok(
                new Receipt(command.orderId(), command.productId(), command.quantity(), outcome.name()));
    }

    // 扣减和回补使用同一套请求字段和校验规则。
    private void validateCommand(Command command) {
        if (!validOrderId(command.orderId()) || command.productId().isBlank()
                || command.productId().codePointCount(0, command.productId().length()) > 128
                || command.quantity() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单号、商品编号或件数不合法");
        }
    }

    private boolean validOrderId(String value) {
        try {
            UUID id = UUID.fromString(value);
            return id.version() == 4 && id.variant() == 2 && id.toString().equals(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public record Command(String orderId, String productId, int quantity) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Command fromJson(JsonNode body) {
            JsonNode orderId = body.path("orderId");
            JsonNode productId = body.path("productId");
            JsonNode quantity = body.path("quantity");
            if (!orderId.isString() || !productId.isString()
                    || !quantity.isIntegralNumber() || !quantity.canConvertToInt()) {
                throw new IllegalArgumentException("商品编号和订单号须为字符串，件数须为 32 位整数");
            }
            return new Command(orderId.stringValue(), productId.stringValue(), quantity.intValue());
        }
    }

    public record Receipt(String orderId, String productId, int quantity, String operation) {}
}
