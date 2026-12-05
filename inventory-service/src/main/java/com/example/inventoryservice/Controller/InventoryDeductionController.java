package com.example.inventoryservice.Controller;

import com.example.inventoryservice.Service.InventoryDeductionService;
import com.example.inventoryservice.Service.InventoryBatchService;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

@RestController
public class InventoryDeductionController {
    private final InventoryDeductionService service;
    private final InventoryBatchService batches;

    public InventoryDeductionController(InventoryDeductionService service, InventoryBatchService batches) {
        this.service = service;
        this.batches = batches;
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

    @PostMapping("/internal/inventory/batch-deductions")
    public ResponseEntity<?> deductBatch(@RequestBody BatchCommand command, HttpServletRequest request,
                                         HttpServletResponse response) {
        return batchOperation(command, request, response, false);
    }

    @PostMapping("/internal/inventory/batch-releases")
    public ResponseEntity<?> releaseBatch(@RequestBody BatchCommand command, HttpServletRequest request,
                                          HttpServletResponse response) {
        return batchOperation(command, request, response, true);
    }

    private ResponseEntity<?> batchOperation(BatchCommand command, HttpServletRequest request,
                                             HttpServletResponse response, boolean release) {
        String requestId = InventoryApiErrors.requestId(request, response);
        if (!validOrderId(command.orderId()) || command.items() == null
                || command.items().size() < 2 || command.items().size() > 10) {
            throw invalidBatch();
        }
        var ids = new HashSet<String>();
        for (var line : command.items()) {
            if (line == null || !validProductId(line.productId()) || line.quantity() < 1 || !ids.add(line.productId())) {
                throw invalidBatch();
            }
        }
        var items = command.items().stream().sorted(Comparator.comparing(InventoryBatchService.Line::productId)).toList();
        var outcome = release ? batches.release(command.orderId(), items) : batches.deduct(command.orderId(), items);
        return switch (outcome) {
            case DEDUCTED, RELEASED -> ResponseEntity.ok(new BatchReceipt(command.orderId(), items, outcome.name()));
            case OUT_OF_STOCK -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new InventoryApiErrors.ErrorBody(outcome.name(), "有商品库存不足，整批未扣库存", requestId));
            case NO_DEDUCTION -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new InventoryApiErrors.ErrorBody(outcome.name(), "没有成功的原批量扣减流水", requestId));
        };
    }

    private static ResponseStatusException invalidBatch() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量库存请求需要合法订单号和 2 至 10 个不同商品");
    }

    private static boolean validProductId(String id) {
        return id != null && !id.isBlank() && id.codePointCount(0, id.length()) <= 128;
    }

    // 扣减和回补使用同一套请求字段和校验规则。
    private void validateCommand(Command command) {
        if (!validOrderId(command.orderId()) || !validProductId(command.productId())
                || command.quantity() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单号、商品编号或件数不合法");
        }
    }

    private boolean validOrderId(String value) {
        if (value == null) return false;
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
    public record BatchCommand(String orderId, List<InventoryBatchService.Line> items) {}
    public record BatchReceipt(String orderId, List<InventoryBatchService.Line> items, String operation) {}
}
