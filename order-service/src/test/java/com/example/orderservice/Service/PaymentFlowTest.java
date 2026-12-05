package com.example.orderservice.Service;

import com.alipay.api.internal.util.AlipaySignature;
import com.example.orderservice.Controller.AlipayNotificationController;
import com.example.orderservice.Controller.OrderTraceFilter;
import com.example.orderservice.Mapper.AlipaySandboxPaymentMapper;
import com.example.orderservice.Mapper.OrderMapper;
import com.example.orderservice.Mapper.RefundMapper;
import com.example.orderservice.Controller.RefundController;
import com.example.orderservice.Controller.OrderApiErrors;
import com.example.orderservice.client.AlipaySandboxClient;
import com.example.orderservice.client.InventoryClient;
import org.apache.ibatis.session.Configuration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.orderservice.security.MallPrincipal;
import com.example.orderservice.Mapper.MallUserMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.LinkedMultiValueMap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.example.orderservice.client.InventoryClient.StockResult.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 每个用例使用独立的内存订单库和临时 RSA 密钥，运行时无需本机 MySQL 或支付宝账号。 */
public class PaymentFlowTest {
    private static final String BUYER = "demo-001";
    private static final String PID = "2088000000000001";
    private static final String ORDER = "321b29ce-47c2-413f-8e18-791ea5bba84c";
    private static final String MERCHANT_NO = ORDER.replace("-", "");
    private JdbcTemplate db;
    private OrderMapper orders;
    private AlipaySandboxPaymentMapper payments;
    private AlipaySandboxClient alipay;
    private AlipaySandboxService service;
    private RefundService refunds;
    private InventoryClient inventory;
    private MockMvc http;
    private String providerPrivate;

    public static LocalDateTime databaseTime(int precision) {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    @BeforeEach
    void setup(@TempDir Path keys) throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(ds);
        db.execute("CREATE ALIAS UTC_TIMESTAMP FOR 'com.example.orderservice.Service.PaymentFlowTest.databaseTime'");
        db.execute("CREATE ALIAS POW FOR 'java.lang.Math.pow'");
        db.execute("""
                CREATE TABLE orders(order_id VARCHAR PRIMARY KEY, buyer_id VARCHAR, idempotency_key VARCHAR,
                product_id VARCHAR, product_name VARCHAR, unit_price_cents BIGINT, quantity INT, amount_cents BIGINT,
                status VARCHAR, expires_at TIMESTAMP, cancel_reason VARCHAR, created_at TIMESTAMP,
                updated_at TIMESTAMP, next_payment_attempt_at TIMESTAMP, inventory_error_code VARCHAR,
                next_stock_attempt_at TIMESTAMP, stock_attempts BIGINT DEFAULT 0, item_count INT DEFAULT 1)
                """);
        db.execute("""
                CREATE TABLE alipay_sandbox_payments(order_id VARCHAR PRIMARY KEY, out_trade_no VARCHAR UNIQUE,
                amount_cents BIGINT, trade_no VARCHAR UNIQUE, paid_at TIMESTAMP, created_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE alipay_sandbox_refunds(order_id VARCHAR PRIMARY KEY, out_request_no VARCHAR UNIQUE,
                amount_cents BIGINT, requested_at TIMESTAMP, confirmed_at TIMESTAMP, attempts INT DEFAULT 0,
                next_attempt_at TIMESTAMP, review_decision VARCHAR, reviewed_by VARCHAR, reviewed_at TIMESTAMP)
                """);
        db.update("""
                INSERT INTO orders(order_id,buyer_id,amount_cents,quantity,status,expires_at)
                VALUES (?,?,5800,1,'PENDING_PAYMENT',?)
                """, ORDER, BUYER, databaseTime(3).minusMinutes(1));
        var config = new Configuration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(OrderMapper.class);
        config.addMapper(RefundMapper.class);
        config.addMapper(AlipaySandboxPaymentMapper.class);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        orders = session.getMapper(OrderMapper.class);
        payments = session.getMapper(AlipaySandboxPaymentMapper.class);
        var orderService = new OrderService();
        ReflectionTestUtils.setField(orderService, "orderMapper", orders);

        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var provider = generator.generateKeyPair();
        providerPrivate = Base64.getEncoder().encodeToString(provider.getPrivate().getEncoded());
        var pub = Files.write(keys.resolve("provider.pub"), Base64.getEncoder().encode(provider.getPublic().getEncoded()));
        var priv = Files.write(keys.resolve("merchant.key"),
                Base64.getEncoder().encode(generator.generateKeyPair().getPrivate().getEncoded()));
        alipay = spy(new AlipaySandboxClient("12345", priv.toString(), pub.toString(),
                "https://sandbox.example.test/api/payments/alipay/notify", PID));
        service = new AlipaySandboxService(orderService, orders, payments, alipay, new DataSourceTransactionManager(ds));
        inventory = mock(InventoryClient.class);
        refunds = new RefundService(orderService, orders, payments, session.getMapper(RefundMapper.class),
                alipay, new DataSourceTransactionManager(ds));
        db.update("UPDATE orders SET created_at=UTC_TIMESTAMP(3)");
        http = MockMvcBuilders.standaloneSetup(new AlipayNotificationController(service), new RefundController(refunds))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new OrderApiErrors())
                .addFilters(new OrderTraceFilter()).build();
    }

    @Test
    void neverStartedPaymentReleasesStockOnlyAfterReceipt() {
        new PaymentTimeoutService(orders, service, 50).processDueOrders();
        assertEquals("PENDING_RELEASE", orderStatus());
        var recovery = new StockReservationService(orders, inventory, 50);
        when(inventory.release(any(), anyString())).thenReturn(UNKNOWN, RELEASED);
        recovery.recoverReleases();
        assertEquals("PENDING_RELEASE", orderStatus());
        db.update("UPDATE orders SET next_payment_attempt_at=NULL WHERE order_id=?", ORDER);
        recovery.recoverReleases();
        recovery.recoverReleases();
        assertEquals("CANCELLED", orderStatus());
        verify(inventory, times(2)).release(any(), anyString());
        verify(alipay, never()).queryTrade(any());
    }

    @Test
    void verifiedMissingProviderTradeCancelsAndReleasesExactlyOnce() {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        doReturn(new AlipaySandboxClient.TradeQuery(AlipaySandboxClient.TradeState.NOT_FOUND, null))
                .when(alipay).queryTrade(any());
        when(inventory.release(any(), anyString())).thenReturn(RELEASED);
        new PaymentTimeoutService(orders, service, 50).processDueOrders();
        assertEquals("PENDING_RELEASE", orderStatus());
        var recovery = new StockReservationService(orders, inventory, 50);
        recovery.recoverReleases();
        recovery.recoverReleases();

        assertEquals("CANCELLED", orderStatus());
        assertNull(payments.findByOrderId(ORDER).paidAt());
        verify(alipay, never()).closeUnpaidTrade(any(), any());
        verify(inventory, times(1)).release(any(), anyString());
    }

    @Test
    void alreadyClosedProviderTradeCanRecoverAfterRestart() {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        doReturn(new AlipaySandboxClient.TradeQuery(AlipaySandboxClient.TradeState.CLOSED, null))
                .when(alipay).queryTrade(any());
        service.closeExpiredPayment(orders.findByIdAndBuyer(ORDER, BUYER));
        assertEquals("PENDING_RELEASE", orderStatus());
    }

    @Test
    void queryFailureKeepsStockAndOrderPending() {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        doThrow(new AlipaySandboxException(org.springframework.http.HttpStatus.BAD_GATEWAY, "UNKNOWN", "未确认"))
                .when(alipay).queryTrade(any());
        var worker = new PaymentTimeoutService(orders, service, 50);
        worker.processDueOrders();
        assertEquals("PENDING_PAYMENT", orderStatus());
        verifyNoInteractions(inventory);
    }

    @Test
    void beforeDeadlineWorkerDoesNotCancel() {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        db.update("UPDATE orders SET expires_at=?", databaseTime(3).plusMinutes(1));
        var worker = new PaymentTimeoutService(orders, service, 50);
        worker.processDueOrders();
        assertEquals("PENDING_PAYMENT", orderStatus());
        verifyNoInteractions(inventory);
        verify(alipay, never()).queryTrade(any());
    }

    @Test
    void failedLocalSigningRollsBackPaymentRecord() {
        db.update("UPDATE orders SET expires_at=?", databaseTime(3).plusMinutes(1));
        doThrow(new IllegalStateException("signing unavailable")).when(alipay).checkoutUrl(any(), any());
        assertThrows(IllegalStateException.class, () -> service.start(BUYER, ORDER));
        assertNull(payments.findByOrderId(ORDER));
    }

    @Test
    void paidNotificationIsIdempotentAndAuditedInDatabase() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        var fields = signed("58.00", PID);
        for (int i = 0; i < 2; i++) {
            notify(fields, "success");
        }
        assertEquals("PAID", orderStatus());
        var saved = payments.findByOrderId(ORDER);
        assertEquals("202612030001", saved.tradeNo());
        assertNotNull(saved.paidAt());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM alipay_sandbox_payments", Integer.class));
        assertEquals("PAID", service.query(BUYER, ORDER).getStatus());
        verify(alipay, never()).queryPaidTrade(any());
    }

    @Test
    void inconsistentNotificationsLeaveBothTablesUnchanged() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        notify(signed("1.00", PID), "failure");
        notify(signed("58.00", "2088000000000002"), "failure");
        var changed = signed("58.00", PID);
        changed.put("trade_no", "202612030002");
        notify(changed, "failure");
        assertNull(payments.findByOrderId(ORDER).paidAt());
        assertEquals("PENDING_PAYMENT", orderStatus());
    }

    @Test
    void closeFailureDoesNotScheduleReleaseAndLatePaymentCanWin() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        var waiting = new AlipaySandboxClient.TradeQuery(AlipaySandboxClient.TradeState.WAITING_PAYMENT, "1234");
        doReturn(waiting).when(alipay).queryTrade(any());
        doThrow(new AlipaySandboxException(org.springframework.http.HttpStatus.BAD_GATEWAY, "UNKNOWN", "未确认"))
                .when(alipay).closeUnpaidTrade(any(), eq("1234"));
        assertThrows(AlipaySandboxException.class,
                () -> service.closeExpiredPayment(orders.findByIdAndBuyer(ORDER, BUYER)));
        notify(signed("58.00", PID), "success");
        assertEquals("PAID", orderStatus());
        assertTrue(orders.findDueStockReleases(50).isEmpty());
    }

    @Test
    void successfulProviderCloseEntersReleaseStage() {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        var waiting = new AlipaySandboxClient.TradeQuery(AlipaySandboxClient.TradeState.WAITING_PAYMENT, "1234");
        doReturn(waiting).when(alipay).queryTrade(any());
        doNothing().when(alipay).closeUnpaidTrade(any(), eq("1234"));
        service.closeExpiredPayment(orders.findByIdAndBuyer(ORDER, BUYER));
        assertEquals("PENDING_RELEASE", orderStatus());
    }

    @Test
    void duplicateQueryCallsProviderOnce() {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        doReturn(null).when(alipay).queryPaidTrade(any());
        service.query(BUYER, ORDER);
        var blocked = assertThrows(AlipaySandboxException.class, () -> service.query(BUYER, ORDER));
        assertEquals(429, blocked.getStatusCode().value());
        verify(alipay, times(1)).queryPaidTrade(any());
    }

    @Test
    void successfulNotificationDuringCloseCannotBeOverwritten() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        var waiting = new AlipaySandboxClient.TradeQuery(AlipaySandboxClient.TradeState.WAITING_PAYMENT, "1234");
        doReturn(waiting).when(alipay).queryTrade(any());
        var paid = signed("58.00", PID);
        doAnswer(invocation -> {
            assertTrue(service.receiveNotification(paid));
            return null;
        }).when(alipay).closeUnpaidTrade(any(), eq("1234"));
        assertThrows(AlipaySandboxException.class,
                () -> service.closeExpiredPayment(orders.findByIdAndBuyer(ORDER, BUYER)));
        assertEquals("PAID", orderStatus());
        assertTrue(orders.findDueStockReleases(50).isEmpty());
    }

    @Test
    void secondRequestCannotEnterWhileFirstQueryStillRuns() {
        var limit = new PaymentQueryLimit();
        limit.enter(ORDER, 0L);
        long later = java.time.Duration.ofSeconds(5).toNanos();
        assertThrows(AlipaySandboxException.class, () -> limit.enter(ORDER, later));
        limit.leave(ORDER);
        assertDoesNotThrow(() -> limit.enter(ORDER, later));
    }

    @Test
    void generatedCheckoutCarriesNotifyUrl() {
        db.update("UPDATE orders SET expires_at=?", databaseTime(3).plusMinutes(5));
        String url = service.start(BUYER, ORDER).paymentUrl();
        assertTrue(java.net.URLDecoder.decode(url, java.nio.charset.StandardCharsets.UTF_8)
                .contains("notify_url=https://sandbox.example.test/api/payments/alipay/notify"));
    }

    @Test
    void missingOriginalDeductionStopsReleaseRetriesUntilReviewed() {
        // 模拟重启后只有库存任务可用，待回补记录已经持久化。
        db.update("UPDATE orders SET status='PENDING_RELEASE', cancel_reason='PAYMENT_TIMEOUT' WHERE order_id=?", ORDER);
        var recovery = new StockReservationService(orders, inventory, 50);
        when(inventory.release(any(), anyString())).thenReturn(NO_DEDUCTION, RELEASED);
        recovery.recoverReleases();
        db.update("UPDATE orders SET next_payment_attempt_at=NULL WHERE order_id=?", ORDER);
        recovery.recoverReleases();
        assertEquals("PENDING_RELEASE", orderStatus());
        assertEquals("NO_DEDUCTION", inventoryErrorCode());
        verify(inventory, times(1)).release(any(), anyString());

        db.update("UPDATE orders SET inventory_error_code=NULL WHERE order_id=?", ORDER);
        recovery.recoverReleases();
        assertEquals("CANCELLED", orderStatus());
        verify(inventory, times(2)).release(any(), anyString());
    }

    @Test
    void invalidDeductionArgumentsPauseWithoutRejectingOrder() {
        db.update("UPDATE orders SET status='PENDING_STOCK' WHERE order_id=?", ORDER);
        when(inventory.deduct(any(), anyString())).thenReturn(INVENTORY_CONFLICT);
        var recovery = new StockReservationService(orders, inventory, 50);
        var order = orders.findByIdAndBuyer(ORDER, BUYER);
        assertEquals("PENDING_STOCK", recovery.process(order, "deduct-test").getStatus());
        assertEquals("INVENTORY_CONFLICT", inventoryErrorCode());
        db.update("UPDATE orders SET next_stock_attempt_at=NULL, updated_at=? WHERE order_id=?",
                databaseTime(3).minusMinutes(1), ORDER);
        recovery.recover();
        assertEquals("PENDING_STOCK", recovery.process(order, "deduct-test").getStatus());
        verify(inventory, times(1)).deduct(any(), anyString());
    }

    @Test
    void refundEndpointChecksBuyerAndRequiresConfirmedPayment() throws Exception {
        String path = "/api/orders/" + ORDER + "/payments/alipay/refund";
        refundAs(path, "other").andExpect(status().isNotFound());
        refundAs(path, BUYER).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_REFUNDABLE"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM alipay_sandbox_refunds", Integer.class));
    }

    @Test
    void lostRefundReceiptRecoveredBeforeRestockingOnce() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        var paid = signed("58.00", PID);
        notify(paid, "success");
        db.update("UPDATE orders SET expires_at=?", databaseTime(3).plusMinutes(14));
        String path = "/api/orders/" + ORDER + "/payments/alipay/refund";
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> refunds.request(BUYER, ORDER).getStatus());
            var second = pool.submit(() -> refunds.request(BUYER, ORDER).getStatus());
            assertEquals("REFUND_PENDING", first.get());
            assertEquals("REFUND_PENDING", second.get());
        } finally {
            pool.shutdownNow();
        }
        refundAs(path, BUYER).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("REFUND_PENDING"));
        refunds.processDue();
        assertEquals("REFUND_PENDING", orderStatus());
        verify(alipay, never()).refund(any(), anyString());
        verify(alipay, never()).queryRefund(any(), anyString());
        assertTrue(orders.findDueStockReleases(10).isEmpty());
        assertEquals("REFUNDING", refunds.review("admin-001", ORDER, "APPROVED").getStatus());
        assertEquals("REFUNDING", refunds.review("admin-002", ORDER, "APPROVED").getStatus());
        assertEquals("admin-001", db.queryForObject("SELECT reviewed_by FROM alipay_sandbox_refunds", String.class));
        assertNotNull(db.queryForObject("SELECT reviewed_at FROM alipay_sandbox_refunds", LocalDateTime.class));
        assertThrows(AlipaySandboxException.class, () -> refunds.review("admin-002", ORDER, "REJECTED"));
        String key = "R" + MERCHANT_NO;
        doReturn(false).when(alipay).refund(any(), eq(key));
        refunds.processDue();
        assertTrue(orders.findDueStockReleases(10).isEmpty());
        db.update("UPDATE alipay_sandbox_refunds SET next_attempt_at=UTC_TIMESTAMP(3)");
        doReturn(true).when(alipay).queryRefund(any(), eq(key));
        refunds.processDue();
        assertEquals("REFUND_RELEASE", orderStatus());
        assertNotNull(db.queryForObject("SELECT confirmed_at FROM alipay_sandbox_refunds", LocalDateTime.class));
        notify(paid, "success");
        when(inventory.release(any(), anyString())).thenReturn(UNKNOWN, RELEASED);
        var worker = new StockReservationService(orders, inventory, 10);
        worker.recoverReleases();
        assertEquals("REFUND_RELEASE", orderStatus());
        db.update("UPDATE orders SET next_payment_attempt_at=NULL");
        worker.recoverReleases();
        worker.recoverReleases();
        verify(inventory, times(2)).release(any(), anyString());
        refundAs(path, BUYER).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUNDED"));
        assertEquals("REFUNDED", service.query(BUYER, ORDER).getStatus());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM alipay_sandbox_refunds", Integer.class));
        verify(alipay, times(1)).refund(any(), eq(key));
    }

    @Test
    void unresolvedRefundPausesForReviewWithoutReleasingStock() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        notify(signed("58.00", PID), "success");
        refunds.request(BUYER, ORDER);
        refunds.review("admin-001", ORDER, "APPROVED");
        db.update("UPDATE alipay_sandbox_refunds SET attempts=7");
        doReturn(false).when(alipay).queryRefund(any(), anyString());
        doReturn(false).when(alipay).refund(any(), anyString());
        refunds.processDue();
        refunds.processDue();
        assertEquals("REFUND_REVIEW", orderStatus());
        assertTrue(orders.findDueStockReleases(10).isEmpty());
        verify(alipay, times(1)).refund(any(), anyString());
    }

    @Test
    void rejectedRefundKeepsOriginalPaymentAndCannotEnterWorkerQueue() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        notify(signed("58.00", PID), "success");
        refunds.request(BUYER, ORDER);
        assertEquals("REFUND_REJECTED", refunds.review("admin-001", ORDER, "REJECTED").getStatus());
        assertEquals("REFUND_REJECTED", refunds.request(BUYER, ORDER).getStatus());
        assertThrows(AlipaySandboxException.class, () -> refunds.review("admin-002", ORDER, "APPROVED"));
        refunds.processDue();
        assertNotNull(payments.findByOrderId(ORDER).paidAt());
        assertTrue(orders.findDueStockReleases(10).isEmpty());
        verify(alipay, never()).refund(any(), anyString());
        verify(alipay, never()).queryRefund(any(), anyString());
    }

    @Test
    void legacyAttemptWithoutApprovalOnlyQueriesAndPauses() throws Exception {
        payments.insert(ORDER, MERCHANT_NO, 5800);
        notify(signed("58.00", PID), "success");
        refunds.request(BUYER, ORDER);
        db.update("UPDATE orders SET status='REFUNDING'");
        db.update("UPDATE alipay_sandbox_refunds SET attempts=7, next_attempt_at=UTC_TIMESTAMP(3)");
        doReturn(false).when(alipay).queryRefund(any(), anyString());
        refunds.processDue();
        assertEquals("REFUND_REVIEW", orderStatus());
        verify(alipay, times(1)).queryRefund(any(), anyString());
        verify(alipay, never()).refund(any(), anyString());
    }

    @Test
    void sdkRefundChecksOriginalTradeAmountAndRequestNumber() throws Exception {
        var sdk = mock(com.alipay.api.AlipayClient.class);
        ReflectionTestUtils.setField(alipay, "client", sdk);
        var payment = new com.example.orderservice.pojo.AlipaySandboxPayment(
                ORDER, MERCHANT_NO, 5800, "12345", databaseTime(3));
        var reply = new com.alipay.api.response.AlipayTradeRefundResponse();
        reply.setCode("10000");
        reply.setTradeNo("12345");
        reply.setOutTradeNo(MERCHANT_NO);
        reply.setRefundFee("58.00");
        reply.setFundChange("Y");
        when(sdk.execute(any(com.alipay.api.request.AlipayTradeRefundRequest.class))).thenReturn(reply);
        String key = "R" + MERCHANT_NO;
        assertTrue(alipay.refund(payment, key));
        reply.setFundChange("N");
        assertFalse(alipay.refund(payment, key));
        reply.setRefundFee("5.80");
        assertThrows(AlipaySandboxException.class, () -> alipay.refund(payment, key));

        var query = new com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse();
        query.setCode("10000");
        query.setRefundStatus("REFUND_SUCCESS");
        query.setTradeNo("12345");
        query.setOutTradeNo(MERCHANT_NO);
        query.setRefundAmount("58");
        query.setOutRequestNo(key);
        when(sdk.execute(any(com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest.class))).thenReturn(query);
        assertTrue(alipay.queryRefund(payment, key));
        query.setOutRequestNo("another");
        assertThrows(AlipaySandboxException.class, () -> alipay.queryRefund(payment, key));
    }

    private ResultActions refundAs(String path, String buyer) throws Exception {
        var principal = new MallPrincipal(new MallUserMapper.Account(buyer, buyer, buyer, "unused", "USER", 0, null));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        try {
            return http.perform(post(path));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private String inventoryErrorCode() {
        return db.queryForObject("SELECT inventory_error_code FROM orders WHERE order_id=?", String.class, ORDER);
    }

    private String orderStatus() {
        return orders.findByIdAndBuyer(ORDER, BUYER).getStatus();
    }

    private Map<String, String> signed(String amount, String seller) throws Exception {
        var fields = new HashMap<>(Map.of("app_id", "12345", "seller_id", seller, "out_trade_no", MERCHANT_NO,
                "trade_no", "202612030001", "trade_status", "TRADE_SUCCESS", "total_amount", amount));
        String sign = AlipaySignature.rsaSign(AlipaySignature.getSignContent(fields), providerPrivate, "UTF-8", "RSA2");
        fields.put("sign_type", "RSA2");
        fields.put("sign", sign);
        return fields;
    }

    private void notify(Map<String, String> fields, String expected) throws Exception {
        var form = new LinkedMultiValueMap<String, String>();
        fields.forEach(form::add);
        http.perform(post("/api/payments/alipay/notify").params(form)
                        .header("X-Request-ID", "not a valid trace").contentType("application/x-www-form-urlencoded"))
                .andExpect(status().isOk()).andExpect(content().string(expected))
                .andExpect(header().string("X-Request-ID", org.hamcrest.Matchers.matchesPattern("[0-9a-f-]{36}")));
    }
}
