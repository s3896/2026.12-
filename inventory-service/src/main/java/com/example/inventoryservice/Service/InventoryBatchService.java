package com.example.inventoryservice.Service;

import com.example.inventoryservice.Mapper.InventoryBatchMapper;
import com.example.inventoryservice.Mapper.ProductMapper;
import com.fasterxml.jackson.annotation.JsonCreator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Service
public class InventoryBatchService {
    public enum Outcome { DEDUCTED, OUT_OF_STOCK, RELEASED, NO_DEDUCTION }

    private final InventoryBatchMapper batches;
    private final ProductMapper products;
    private final ObjectMapper json;

    public InventoryBatchService(InventoryBatchMapper batches, ProductMapper products, ObjectMapper json) {
        this.batches = batches;
        this.products = products;
        this.json = json;
    }

    @Transactional
    public Outcome deduct(String id, List<Line> items) {
        String payload = json.writeValueAsString(items);
        batches.prepare(id, payload);
        var batch = batches.findForUpdate(id);
        verifyCommand(batch, payload);
        if (!"PENDING".equals(batch.result())) {
            return "OUT_OF_STOCK".equals(batch.result()) ? Outcome.OUT_OF_STOCK : Outcome.DEDUCTED;
        }
        // 先按固定 SKU 顺序锁定并检查全部商品，再开始扣减。缺货时整批库存不变。
        for (Line item : items) {
            Integer stock = products.lockAvailableStock(item.productId());
            if (stock == null || stock < item.quantity()) {
                batches.saveResult(id, "OUT_OF_STOCK");
                return Outcome.OUT_OF_STOCK;
            }
        }
        for (Line item : items) {
            if (products.deductAvailableStock(item.productId(), item.quantity()) != 1) {
                throw unavailable();
            }
        }
        batches.saveResult(id, "DEDUCTED");
        return Outcome.DEDUCTED;
    }

    @Transactional
    public Outcome release(String id, List<Line> items) {
        var batch = batches.findForUpdate(id);
        if (batch == null) return Outcome.NO_DEDUCTION;
        verifyCommand(batch, json.writeValueAsString(items));
        if ("RELEASED".equals(batch.result())) return Outcome.RELEASED;
        if (!"DEDUCTED".equals(batch.result())) return Outcome.NO_DEDUCTION;
        for (Line item : items) {
            if (products.releaseAvailableStock(item.productId(), item.quantity()) != 1) {
                throw unavailable();
            }
        }
        batches.saveResult(id, "RELEASED");
        return Outcome.RELEASED;
    }

    private static void verifyCommand(InventoryBatchMapper.Batch saved, String payload) {
        if (!saved.items().equals(payload)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一订单的批量商品或件数不一致");
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "库存服务暂未确认整批结果");
    }

    public record Line(String productId, int quantity) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Line fromJson(JsonNode body) {
            var id = body.path("productId");
            var count = body.path("quantity");
            if (!id.isString() || !count.isIntegralNumber() || !count.canConvertToInt()) {
                throw new IllegalArgumentException("商品编号和件数格式不正确");
            }
            return new Line(id.stringValue(), count.intValue());
        }
    }
}
