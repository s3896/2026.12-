package com.example.inventoryservice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/** 通过真实 HTTP 入口校验过滤器、Controller、MyBatis 事务及幂等回执。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:inventory-contract;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "inventory.internal.token=integration_test_only_stock_token_00000000"
})
class InternalInventoryTest {
    private static final String TOKEN = "integration_test_only_stock_token_00000000";
    private static final String SKU = "TEST-001";
    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate db;
    @Autowired
    ObjectMapper json;

    @BeforeEach
    void seed() {
        db.execute("DROP TABLE IF EXISTS inventory_operations");
        db.execute("DROP TABLE IF EXISTS products");
        db.execute("""
                CREATE TABLE products(product_id VARCHAR(128) PRIMARY KEY, name VARCHAR NOT NULL,
                price_cents BIGINT NOT NULL, available_stock INT NOT NULL CHECK (available_stock >= 0),
                description VARCHAR(2000) DEFAULT '', image_key VARCHAR(255),
                status VARCHAR(12) NOT NULL DEFAULT 'ON_SALE', revision INT NOT NULL DEFAULT 0)
                """);
        db.execute("""
                CREATE TABLE inventory_operations(order_id CHAR(36), operation VARCHAR(16),
                product_id VARCHAR(128) NOT NULL, quantity INT NOT NULL CHECK (quantity > 0),
                result VARCHAR(20) NOT NULL, PRIMARY KEY(order_id, operation))
                """);
        db.update("INSERT INTO products(product_id, name, price_cents, available_stock) VALUES (?, '测试商品', 5800, 1)", SKU);
    }

    @Test
    void internalWritesRequireSharedTokenAndProductsRemainPublic() throws Exception {
        String order = nextOrder();
        for (String path : List.of("deductions", "releases")) {
            expect(post(path, order, SKU, 1, null), 401, "INVENTORY_CALLER_UNAUTHORIZED");
            expect(post(path, order, SKU, 1, TOKEN + "different"), 401, "INVENTORY_CALLER_UNAUTHORIZED");
        }
        assertEquals(1, stock());
        assertEquals(0, operationCount(order, "DEDUCT"));
        assertEquals(0, operationCount(order, "RELEASE"));
        var product = http.send(HttpRequest.newBuilder(uri("/api/products/" + SKU)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, product.statusCode());
    }

    @Test
    void concurrentOrdersCannotOversellAndRetriesKeepFirstResult() throws Exception {
        String first = nextOrder();
        String second = nextOrder();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Receipt>> attempts = new ArrayList<>();
            for (String order : List.of(first, first, first, second, second, second)) {
                attempts.add(pool.submit(() -> post("deductions", order, SKU, 1, TOKEN)));
            }
            Receipt firstResult = attempts.get(0).get();
            boolean firstWon = firstResult.status() == 200;
            for (int i = 0; i < attempts.size(); i++) {
                boolean won = (i < 3) == firstWon;
                expect(attempts.get(i).get(), won ? 200 : 409, won ? "DEDUCTED" : "OUT_OF_STOCK");
            }
            String winner = firstWon ? first : second;
            String rejected = firstWon ? second : first;
            assertEquals(0, stock());
            expect(post("releases", winner, SKU, 1, TOKEN), 200, "RELEASED");
            expect(post("deductions", rejected, SKU, 1, TOKEN), 409, "OUT_OF_STOCK");
            expect(post("deductions", winner, SKU, 1, TOKEN), 200, "DEDUCTED");
            assertEquals(1, stock());
            assertEquals(1, operationCount(winner, "DEDUCT"));
            assertEquals(1, operationCount(rejected, "DEDUCT"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentReleaseIncrementsStockOnce() throws Exception {
        String order = nextOrder();
        expect(post("deductions", order, SKU, 1, TOKEN), 200, "DEDUCTED");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            var tasks = new ArrayList<Future<Receipt>>();
            for (int i = 0; i < 6; i++) {
                tasks.add(pool.submit(() -> post("releases", order, SKU, 1, TOKEN)));
            }
            for (var task : tasks) {
                expect(task.get(), 200, "RELEASED");
            }
            assertEquals(1, stock());
            assertEquals(1, operationCount(order, "RELEASE"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void hiddenProductRejectsNewDeductionsAndKeepsOldReleaseWorking() throws Exception {
        String historicOrder = nextOrder();
        db.update("UPDATE products SET available_stock=2 WHERE product_id=?", SKU);
        expect(post("deductions", historicOrder, SKU, 1, TOKEN), 200, "DEDUCTED");
        for (String state : List.of("OFF_SALE", "DELETED")) {
            db.update("UPDATE products SET status=? WHERE product_id=?", state, SKU);
            var detail = http.send(HttpRequest.newBuilder(uri("/api/products/" + SKU)).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(404, detail.statusCode());
            expect(post("deductions", nextOrder(), SKU, 1, TOKEN), 409, "OUT_OF_STOCK");
            assertEquals(1, stock());
        }
        var admin = http.send(HttpRequest.newBuilder(uri("/internal/inventory/products")).GET().build(),
                HttpResponse.BodyHandlers.discarding());
        assertEquals(401, admin.statusCode());
        expect(post("releases", historicOrder, SKU, 1, TOKEN), 200, "RELEASED");
        assertEquals(2, stock());
    }

    @Test
    void invalidRequestsAndMismatchedArgumentsDoNotChangeInventory() throws Exception {
        String order = nextOrder();
        expect(post("releases", order, SKU, 1, TOKEN), 409, "NO_DEDUCTION");
        assertEquals(0, operationCount(order, "RELEASE"));
        expect(post("deductions", order, SKU, 1.5, TOKEN), 400, "VALIDATION_ERROR");
        expect(post("deductions", order, SKU, 1, TOKEN), 200, "DEDUCTED");
        expect(post("releases", order, "WRONG-SKU", 1, TOKEN), 409, "INVENTORY_CONFLICT");
        expect(post("deductions", order, SKU, 2, TOKEN), 409, "INVENTORY_CONFLICT");
        assertEquals(0, stock());
        assertEquals(0, operationCount(order, "RELEASE"));
    }

    @Test
    void failedReleaseRollsBackLedgerAndCanRetry() throws Exception {
        String order = nextOrder();
        expect(post("deductions", order, SKU, 1, TOKEN), 200, "DEDUCTED");
        db.update("UPDATE products SET available_stock=? WHERE product_id=?", Integer.MAX_VALUE, SKU);
        expect(post("releases", order, SKU, 1, TOKEN), 503, "SERVICE_UNAVAILABLE");
        assertEquals(Integer.MAX_VALUE, stock());
        assertEquals(0, operationCount(order, "RELEASE"));

        db.update("UPDATE products SET available_stock=0 WHERE product_id=?", SKU);
        expect(post("releases", order, SKU, 1, TOKEN), 200, "RELEASED");
        assertEquals(1, stock());
        assertEquals(1, operationCount(order, "RELEASE"));
    }

    private Receipt post(String operation, String order, String product, Number quantity, String token) throws Exception {
        var request = HttpRequest.newBuilder(uri("/internal/inventory/" + operation))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .header("X-Request-ID", "inventory-regression")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                        "orderId", order, "productId", product, "quantity", quantity))));
        if (token != null) request.header("X-Inventory-Token", token);
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("inventory-regression", response.headers().firstValue("X-Request-ID").orElse(null));
        return new Receipt(response.statusCode(), json.readTree(response.body()));
    }

    private static void expect(Receipt receipt, int status, String result) {
        assertEquals(status, receipt.status(), () -> receipt.body().toString());
        assertEquals(result, receipt.body().path(status == 200 ? "operation" : "code").asString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static String nextOrder() {
        return UUID.randomUUID().toString();
    }

    private int stock() {
        return db.queryForObject("SELECT available_stock FROM products WHERE product_id=?", Integer.class, SKU);
    }

    private int operationCount(String order, String operation) {
        return db.queryForObject("SELECT COUNT(*) FROM inventory_operations WHERE order_id=? AND operation=?",
                Integer.class, order, operation);
    }

    private record Receipt(int status, JsonNode body) {}
}
