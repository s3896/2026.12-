package com.example.orderservice.client;

import com.example.orderservice.pojo.Order;
import com.example.orderservice.pojo.OrderLine;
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
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/** 订单服务访问商品库存服务的 HTTP 客户端，负责查商品、扣减和回补库存。 */
@Component
public class InventoryClient {
    public enum StockResult {
        DEDUCTED, RELEASED, OUT_OF_STOCK, UNKNOWN,
        NO_DEDUCTION, INVENTORY_CONFLICT, VALIDATION_ERROR;

        public boolean needsReview() {
            return this == NO_DEDUCTION || this == INVENTORY_CONFLICT || this == VALIDATION_ERROR;
        }
    }

    private static final Logger log = LoggerFactory.getLogger(InventoryClient.class);
    private final RestClient restClient;
    private final String token;

    // 两个接口共用从配置读取的服务地址和同一个 RestClient。
    public InventoryClient(RestClient.Builder builder, @Value("${inventory.base-url}") String baseUrl,
                           @Value("${inventory.internal.token}") String token) {
        var factory = new SimpleClientHttpRequestFactory();
        // 毫秒。建立连接最多等 1 秒，读取响应的等待上限为 2 秒。
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2000);

        this.token = token;
        // 使用 Spring Boot 提供的 Builder，让库存请求继承当前链路并记录客户端耗时。
        this.restClient = builder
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
        return submit("/internal/inventory/deductions", StockResult.DEDUCTED, order, requestId);
    }

    /** 回补沿用原扣减参数。只有合法的 RELEASED 回执才允许取消订单。 */
    public StockResult release(Order order, String requestId) {
        return submit("/internal/inventory/releases", StockResult.RELEASED, order, requestId);
    }

    private StockResult submit(String path, StockResult expected, Order order, String requestId) {
        var command = new StockCommand(order.getOrderId(), order.getProductId(), order.getQuantity());
        return send(path, expected, command.orderId(), command, StockReceipt.class,
                receipt -> matchesReceipt(command, receipt, expected.name()), requestId);
    }

    public StockResult deductBatch(String orderId, List<OrderLine> items, String requestId) {
        return submitBatch("/internal/inventory/batch-deductions", StockResult.DEDUCTED, orderId, items, requestId);
    }

    public StockResult releaseBatch(String orderId, List<OrderLine> items, String requestId) {
        return submitBatch("/internal/inventory/batch-releases", StockResult.RELEASED, orderId, items, requestId);
    }

    private StockResult submitBatch(String path, StockResult expected, String orderId, List<OrderLine> items, String requestId) {
        var lines = items.stream().map(item -> new StockLine(item.productId(), item.quantity()))
                .sorted(Comparator.comparing(StockLine::productId)).toList();
        var command = new BatchCommand(orderId, lines);
        return send(path, expected, orderId, command, BatchReceipt.class,
                receipt -> receipt != null && orderId.equals(receipt.orderId())
                        && expected.name().equals(receipt.operation()) && lines.equals(receipt.items()), requestId);
    }

    private <T> StockResult send(String path, StockResult expected, String orderId, Object command,
                                 Class<T> receiptType, Predicate<T> matches, String requestId) {
        try {
            T receipt = restClient.post()
                    .uri(path)
                    .header("X-Inventory-Token", token)
                    .header("X-Request-ID", requestId)
                    .body(command)
                    .retrieve()
                    .body(receiptType);
            if (matches.test(receipt)) {
                return expected;
            }
            log.warn("库存回执无效 orderId={} operation={} requestId={}", orderId, expected, requestId);
        } catch (HttpClientErrorException e) {
            StockResult rejection = readRejection(e, expected);
            if (rejection != StockResult.UNKNOWN) {
                return rejection;
            }
            log.warn("库存接口拒绝请求 orderId={} operation={} requestId={} status={}",
                    orderId, expected, requestId, e.getStatusCode().value());
        } catch (RestClientException e) {
            // 网络、配置或存储故障恢复后，沿同一个订单号重试。
            log.warn("库存结果未知 orderId={} operation={} requestId={} error={}",
                    orderId, expected, requestId, e.getClass().getSimpleName());
        }
        return StockResult.UNKNOWN;
    }

    private StockResult readRejection(HttpClientErrorException exception, StockResult expected) {
        int status = exception.getStatusCode().value();
        if (status != 400 && status != 409) {
            return StockResult.UNKNOWN;
        }
        StockError error;
        try {
            error = exception.getResponseBodyAs(StockError.class);
        } catch (RestClientException | IllegalStateException e) {
            return StockResult.UNKNOWN;
        }
        if (error == null || error.code() == null) {
            return StockResult.UNKNOWN;
        }
        if (status == 400) {
            return "VALIDATION_ERROR".equals(error.code()) ? StockResult.VALIDATION_ERROR : StockResult.UNKNOWN;
        }
        return switch (error.code()) {
            case "OUT_OF_STOCK" -> expected == StockResult.DEDUCTED ? StockResult.OUT_OF_STOCK : StockResult.UNKNOWN;
            case "NO_DEDUCTION" -> expected == StockResult.RELEASED ? StockResult.NO_DEDUCTION : StockResult.UNKNOWN;
            case "INVENTORY_CONFLICT" -> StockResult.INVENTORY_CONFLICT;
            default -> StockResult.UNKNOWN;
        };
    }

    private static boolean matchesReceipt(StockCommand command, StockReceipt receipt, String operation) {
        return receipt != null && operation.equals(receipt.operation())
                && command.orderId().equals(receipt.orderId())
                && command.productId().equals(receipt.productId())
                && command.quantity().equals(receipt.quantity());
    }

    // 扣减和回补共用命令及回执格式。
    private record StockCommand(String orderId, String productId, Integer quantity) {}

    private record StockReceipt(String orderId, String productId, Integer quantity, String operation) {}
    private record StockLine(String productId, int quantity) {}
    private record BatchCommand(String orderId, List<StockLine> items) {}
    private record BatchReceipt(String orderId, List<StockLine> items, String operation) {}

    // 扣减分支只需要错误码，允许响应包含 message 和 requestId 等字段。
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StockError(String code) {}
}
