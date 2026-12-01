package com.example.orderservice.client;

import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.ProductSnapshot;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class InventoryClient {
    public enum StockResult { DEDUCTED, OUT_OF_STOCK, UNKNOWN }

    private static final Logger log = LoggerFactory.getLogger(InventoryClient.class);
    private final RestClient restClient;

    public InventoryClient(@Value("${inventory.base-url}") String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2000);

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    public ProductSnapshot getProduct(String productId, String requestId) {
        ProductSnapshot product;
        try {
            product = restClient.get()
                    .uri("/api/products/{productId}", productId)
                    .header("X-Request-ID", requestId)
                    .retrieve()
                    .body(ProductSnapshot.class);
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在", e);
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "商品服务调用失败", e);
        }

        if (product == null || product.name() == null
                || product.priceCents() == null || product.priceCents() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "商品服务返回的数据不完整");
        }

        return product;
    }

    public StockResult deduct(Order order, String requestId) {
        var command = new StockCommand(order.getOrderId(), order.getProductId(), order.getQuantity());
        try {
            StockReceipt receipt = restClient.post()
                    .uri("/internal/inventory/deductions")
                    .header("X-Request-ID", requestId)
                    .body(command)
                    .retrieve()
                    .body(StockReceipt.class);
            if (receipt != null && "DEDUCTED".equals(receipt.operation())
                    && command.orderId().equals(receipt.orderId())
                    && command.productId().equals(receipt.productId())
                    && command.quantity().equals(receipt.quantity())) {
                return StockResult.DEDUCTED;
            }
            log.warn("库存扣减回执无效 orderId={} requestId={}", command.orderId(), requestId);
        } catch (HttpClientErrorException.Conflict e) {
            try {
                StockError error = e.getResponseBodyAs(StockError.class);
                if (error != null && "OUT_OF_STOCK".equals(error.code())) {
                    return StockResult.OUT_OF_STOCK;
                }
            } catch (RuntimeException invalidErrorBody) {
                log.warn("无法解析库存冲突响应 orderId={} requestId={}", command.orderId(), requestId);
            }
            log.warn("库存服务报告操作冲突 orderId={} requestId={}", command.orderId(), requestId);
        } catch (RestClientException e) {
            log.warn("库存扣减结果未知 orderId={} requestId={} error={}",
                    command.orderId(), requestId, e.getClass().getSimpleName());
        }
        return StockResult.UNKNOWN;
    }

    private record StockCommand(String orderId, String productId, Integer quantity) {}

    private record StockReceipt(String orderId, String productId, Integer quantity, String operation) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StockError(String code) {}
}
