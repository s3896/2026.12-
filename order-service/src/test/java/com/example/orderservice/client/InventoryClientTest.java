package com.example.orderservice.client;

import com.example.orderservice.pojo.Order;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static com.example.orderservice.client.InventoryClient.StockResult.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryClientTest {
    private static final String ORDER_ID = "321b29ce-47c2-413f-8e18-791ea5bba84c";
    private static final String TOKEN = "test_inventory_client_token_0000000000";
    private final AtomicReference<String> receivedToken = new AtomicReference<>();
    private HttpServer server;
    private InventoryClient client;
    private Order order;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        client = new InventoryClient(org.springframework.web.client.RestClient.builder(),
                "http://127.0.0.1:" + server.getAddress().getPort(), TOKEN);
        order = new Order();
        order.setOrderId(ORDER_ID);
        order.setProductId("SKU-1001");
        order.setQuantity(1);
    }

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void knownInventoryRejectionRequiresReviewAndSendsToken() {
        respond("/internal/inventory/releases", 409, "{\"code\":\"NO_DEDUCTION\",\"requestId\":\"test\"}");
        respond("/internal/inventory/deductions", 409, "{\"code\":\"INVENTORY_CONFLICT\"}");
        assertEquals(NO_DEDUCTION, client.release(order, "test"));
        assertEquals(INVENTORY_CONFLICT, client.deduct(order, "test"));
        assertEquals(TOKEN, receivedToken.get());
    }

    @Test
    void configurationErrorAndUnconfirmedReceiptCanRetry() {
        respond("/internal/inventory/deductions", 401, "{\"code\":\"INVENTORY_CALLER_UNAUTHORIZED\"}");
        respond("/internal/inventory/releases", 200, """
                {"orderId":"%s","productId":"SKU-1001","quantity":2,"operation":"RELEASED"}
                """.formatted(ORDER_ID));
        assertEquals(UNKNOWN, client.deduct(order, "test"));
        assertEquals(UNKNOWN, client.release(order, "test"));
    }

    @Test
    void unrecognizedConflictDoesNotPauseRecovery() {
        respond("/internal/inventory/releases", 409, "<html>unexpected proxy response</html>");
        assertEquals(UNKNOWN, client.release(order, "test"));
    }

    @Test
    void productRequestDoesNotCarryInternalToken() {
        respond("/api/products/SKU-1001", 200, "{\"name\":\"Test\",\"priceCents\":5800}");
        assertEquals(5800L, client.getProduct("SKU-1001", "test").priceCents());
        assertNull(receivedToken.get());
    }

    private void respond(String path, int status, String body) {
        server.createContext(path, request -> {
            try (request) {
                receivedToken.set(request.getRequestHeaders().getFirst("X-Inventory-Token"));
                request.getRequestBody().readAllBytes();
                byte[] response = body.getBytes(StandardCharsets.UTF_8);
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(status, response.length);
                request.getResponseBody().write(response);
            }
        });
    }
}
