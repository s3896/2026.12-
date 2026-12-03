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

/** 订单服务访问商品库存服务的 HTTP 客户端，负责查商品和提交扣减请求。 */
@Component
public class InventoryClient {
    /** UNKNOWN 表示结果待确认，订单服务应保留待扣库存状态并重试。 */
    public enum StockResult { DEDUCTED, OUT_OF_STOCK, UNKNOWN }

    private static final Logger log = LoggerFactory.getLogger(InventoryClient.class);
    private final RestClient restClient;

    // 两个接口共用从配置读取的服务地址和同一个 RestClient。
    public InventoryClient(@Value("${inventory.base-url}") String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        // 毫秒。建立连接最多等 1 秒，读取响应的等待上限为 2 秒。
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2000);

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    /** 获取商品快照，供订单服务读取商品名称和下单单价。 */
    public ProductSnapshot getProduct(String productId, String requestId) {
        ProductSnapshot product;
        try {
            // 填入商品编号，透传请求编号，把返回的 JSON 转成商品快照。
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

        // 订单保存名称和单价快照，收到不完整数据时停止建单。
        if (product == null || product.name() == null
                || product.priceCents() == null || product.priceCents() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "商品服务返回的数据不完整");
        }

        return product;
    }

    /** 使用已入库的订单发起扣减。重试时沿用原订单号、商品编号和件数。 */
    public StockResult deduct(Order order, String requestId) {
        var command = new StockCommand(order.getOrderId(), order.getProductId(), order.getQuantity());
        try {
            StockReceipt receipt = restClient.post()
                    .uri("/internal/inventory/deductions")
                    .header("X-Request-ID", requestId)
                    .body(command)
                    .retrieve()
                    .body(StockReceipt.class);
            // 回执的操作类型、订单号、商品编号和件数都对上，才能确认扣减成功。
            if (receipt != null && "DEDUCTED".equals(receipt.operation())
                    && command.orderId().equals(receipt.orderId())
                    && command.productId().equals(receipt.productId())
                    && command.quantity().equals(receipt.quantity())) {
                return StockResult.DEDUCTED;
            }
            log.warn("库存扣减回执无效 orderId={} requestId={}", command.orderId(), requestId);
        } catch (HttpClientErrorException.Conflict e) {
            // 409 还可能表示操作冲突，只有业务错误码 OUT_OF_STOCK 表示库存不足。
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
        // 连接失败、超时或收到无法确认的回执时，由订单侧保留状态并安排重试。
        return StockResult.UNKNOWN;
    }

    // 扣减命令用于发送请求体，回执和错误对象用于解析库存服务响应。
    private record StockCommand(String orderId, String productId, Integer quantity) {}

    private record StockReceipt(String orderId, String productId, Integer quantity, String operation) {}

    // 扣减分支只需要错误码，允许响应包含 message 和 requestId 等字段。
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StockError(String code) {}
}
