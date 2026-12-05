package com.example.orderservice.client;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayTradeCloseModel;
import com.alipay.api.domain.AlipayTradePagePayModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.domain.AlipayTradeRefundModel;
import com.alipay.api.domain.AlipayTradeFastpayRefundQueryModel;
import com.alipay.api.internal.parser.json.ObjectJsonParser;
import com.alipay.api.request.AlipayTradeCloseRequest;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest;
import com.alipay.api.response.AlipayTradeCloseResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.example.orderservice.Service.AlipaySandboxException;
import com.example.orderservice.pojo.AlipaySandboxPayment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.alipay.api.internal.util.AlipaySignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Lazy;

import java.io.IOException;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;

/** 签发沙箱收银台链接，并通过支付宝官方 SDK 查询和关闭交易。 */
@Component
@Lazy
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class AlipaySandboxClient {
    private static final String GATEWAY = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";
    private static final DateTimeFormatter ALIPAY_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private static final Logger log = LoggerFactory.getLogger(AlipaySandboxClient.class);
    private final AlipayClient client;
    private final String appId;
    private final String publicKey;
    private final String sellerId;
    private final String notifyUrl;

    public AlipaySandboxClient(
            @Value("${alipay.sandbox.app-id}") String appId,
            @Value("${alipay.sandbox.private-key-file}") String privateKeyFile,
            @Value("${alipay.sandbox.public-key-file}") String publicKeyFile,
            @Value("${alipay.sandbox.notify-url:}") String notifyUrl,
            @Value("${alipay.sandbox.seller-id:}") String sellerId
    ) {
        if (!appId.matches("[0-9]+")) {
            throw new IllegalStateException("请配置有效的支付宝沙箱 APPID（ALIPAY_SANDBOX_APP_ID）");
        }
        this.appId = appId;
        this.sellerId = sellerId;
        this.notifyUrl = notifyUrl;
        if (!notifyUrl.isBlank()) {
            URI url = URI.create(notifyUrl);
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null
                    || !sellerId.matches("[0-9]{16}")) {
                throw new IllegalStateException("沙箱异步通知需要 HTTPS 回调地址和商户 PID");
            }
        }
        publicKey = readKey(publicKeyFile, "PUBLIC KEY", "ALIPAY_SANDBOX_PUBLIC_KEY_FILE");
        AlipayConfig config = new AlipayConfig();
        config.setServerUrl(GATEWAY);
        config.setAppId(appId);
        config.setPrivateKey(readKey(privateKeyFile, "PRIVATE KEY", "ALIPAY_SANDBOX_PRIVATE_KEY_FILE"));
        config.setAlipayPublicKey(publicKey);
        config.setCharset("UTF-8");
        config.setFormat("json");
        config.setSignType("RSA2");
        config.setConnectTimeout(2_000);
        config.setReadTimeout(4_000);
        try {
            client = new DefaultAlipayClient(config);
        } catch (AlipayApiException e) {
            throw new IllegalStateException("支付宝沙箱 SDK 初始化失败，请检查沙箱密钥配置");
        }
    }

    public String checkoutUrl(AlipaySandboxPayment payment, LocalDateTime expiresAt) {
        AlipayTradePagePayModel model = new AlipayTradePagePayModel();
        model.setOutTradeNo(payment.outTradeNo());
        model.setTotalAmount(amount(payment).toPlainString());
        model.setSubject("商城沙箱订单");
        model.setProductCode("FAST_INSTANT_TRADE_PAY");
        // 订单库以 UTC 保存时间，支付宝以北京时间解释收银台截止时间。
        model.setTimeExpire(ALIPAY_TIME.format(expiresAt.toInstant(ZoneOffset.UTC)));
        AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
        request.setBizModel(model);
        if (!notifyUrl.isBlank()) {
            request.setNotifyUrl(notifyUrl);
        }
        try {
            // GET 模式由 SDK 本地生成已签名的收银台 URL。
            String url = client.pageExecute(request, "GET").getBody();
            if (url != null && url.startsWith(GATEWAY + "?")) {
                return url;
            }
        } catch (AlipayApiException | RuntimeException e) {
            throw sdkFailure("签发收银台链接", payment, e);
        }
        throw gatewayError("支付宝 SDK 返回了无效的收银台链接");
    }

    public enum TradeState { NOT_FOUND, WAITING_PAYMENT, PAID, CLOSED }

    public record TradeQuery(TradeState state, String tradeNo) {}

    /** 把详细查单结果转换为 3.2 主动查单接口需要的返回值。 */
    public String queryPaidTrade(AlipaySandboxPayment payment) {
        TradeQuery result = queryTrade(payment);
        return switch (result.state()) {
            case PAID -> result.tradeNo();
            case NOT_FOUND, WAITING_PAYMENT -> null;
            case CLOSED -> throw new AlipaySandboxException(
                    HttpStatus.CONFLICT, "PAYMENT_CLOSED", "支付宝沙箱交易已关闭");
        };
    }

    public TradeQuery queryTrade(AlipaySandboxPayment payment) {
        AlipayTradeQueryModel model = new AlipayTradeQueryModel();
        model.setOutTradeNo(payment.outTradeNo());
        AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
        request.setBizModel(model);
        AlipayTradeQueryResponse response;
        try {
            // SDK 使用配置中的支付宝公钥验证成功响应的签名。
            response = client.execute(request);
        } catch (AlipayApiException | RuntimeException e) {
            throw sdkFailure("查单", payment, e);
        }
        if (response == null) {
            throw gatewayError("支付宝沙箱未返回查单结果");
        }
        if (!response.isSuccess()) {
            if ("40004".equals(response.getCode()) && "ACQ.TRADE_NOT_EXIST".equals(response.getSubCode())) {
                // SDK 在业务失败且缺签名时也可能返回对象。查无交易会触发补库存，必须有签名并对应本单。
                try {
                    var signed = new ObjectJsonParser<>(AlipayTradeQueryResponse.class)
                            .getSignItem(request, response.getBody());
                    if (payment.outTradeNo().equals(response.getOutTradeNo()) && signed != null
                            && signed.getSign() != null && !signed.getSign().isBlank()) {
                        // 有签名时 client.execute 已使用支付宝公钥验签。
                        return new TradeQuery(TradeState.NOT_FOUND, null);
                    }
                } catch (AlipayApiException e) {
                    throw sdkFailure("查无交易回执检查", payment, e);
                }
                throw gatewayError("支付宝沙箱未返回可核对的查无交易回执");
            }
            log.warn("支付宝查单未成功 outTradeNo={} requestId={} code={} subCode={}", payment.outTradeNo(),
                    MDC.get("requestId"), safeCode(response.getCode()), safeCode(response.getSubCode()));
            throw gatewayError("支付宝沙箱暂时无法确认该交易");
        }
        if (!payment.outTradeNo().equals(response.getOutTradeNo()) || !matchesAmount(payment, response.getTotalAmount())) {
            throw gatewayError("支付宝沙箱返回的订单号或金额与本地记录不一致");
        }
        String status = response.getTradeStatus();
        if ("WAIT_BUYER_PAY".equals(status)) {
            return new TradeQuery(TradeState.WAITING_PAYMENT, response.getTradeNo());
        }
        if ("TRADE_CLOSED".equals(status)) {
            return new TradeQuery(TradeState.CLOSED, null);
        }
        String tradeNo = response.getTradeNo();
        if (("TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status))
                && tradeNo != null && tradeNo.matches("[0-9]{1,64}")) {
            return new TradeQuery(TradeState.PAID, tradeNo);
        }
        throw gatewayError("支付宝沙箱返回了无法确认的交易状态");
    }

    /** 仅在 SDK 验签成功且回执对应刚查到的交易时确认关单。 */
    public void closeUnpaidTrade(AlipaySandboxPayment payment, String tradeNo) {
        if (tradeNo == null || !tradeNo.matches("[0-9]{1,64}")) {
            throw gatewayError("查单未返回有效的支付宝交易号，暂不能关单");
        }
        AlipayTradeCloseModel model = new AlipayTradeCloseModel();
        model.setOutTradeNo(payment.outTradeNo());
        AlipayTradeCloseRequest request = new AlipayTradeCloseRequest();
        request.setBizModel(model);
        AlipayTradeCloseResponse response;
        try {
            response = client.execute(request);
        } catch (AlipayApiException | RuntimeException e) {
            throw sdkFailure("关单", payment, e);
        }
        if (response == null || !"10000".equals(response.getCode()) || !response.isSuccess()
                || !payment.outTradeNo().equals(response.getOutTradeNo())
                || !tradeNo.equals(response.getTradeNo())) {
            throw gatewayError("支付宝沙箱未确认关闭该交易");
        }
    }

    /** 全额原路退。同一支付只允许一个商户退款单号，重复提交仍是同一笔业务。 */
    public boolean refund(AlipaySandboxPayment payment, String requestNo) {
        var model = new AlipayTradeRefundModel();
        model.setOutTradeNo(payment.outTradeNo());
        model.setTradeNo(payment.tradeNo());
        model.setOutRequestNo(requestNo);
        model.setRefundAmount(amount(payment).toPlainString());
        var request = new AlipayTradeRefundRequest();
        request.setBizModel(model);
        AlipayTradeRefundResponse response;
        try {
            response = client.execute(request);
        } catch (AlipayApiException | RuntimeException e) {
            throw sdkFailure("退款", payment, e);
        }
        if (response == null || !response.isSuccess()) {
            log.warn("沙箱退款待核实 outRequestNo={} subCode={}", requestNo,
                    response == null ? "NO_RESPONSE" : safeCode(response.getSubCode()));
            return false;
        }
        if (!payment.outTradeNo().equals(response.getOutTradeNo()) || !payment.tradeNo().equals(response.getTradeNo())
                || !matchesAmount(payment, response.getRefundFee())) {
            throw gatewayError("支付宝退款回执与支付流水不一致");
        }
        // fund_change=N 也可能表示先前已成功，须按本次退款单号核实。
        return "Y".equals(response.getFundChange());
    }

    public boolean queryRefund(AlipaySandboxPayment payment, String requestNo) {
        var model = new AlipayTradeFastpayRefundQueryModel();
        model.setOutTradeNo(payment.outTradeNo());
        model.setOutRequestNo(requestNo);
        var request = new AlipayTradeFastpayRefundQueryRequest();
        request.setBizModel(model);
        AlipayTradeFastpayRefundQueryResponse response;
        try {
            response = client.execute(request);
        } catch (AlipayApiException | RuntimeException e) {
            throw sdkFailure("查询退款", payment, e);
        }
        if (response == null || !response.isSuccess() || !"REFUND_SUCCESS".equals(response.getRefundStatus())) {
            return false;
        }
        if (!requestNo.equals(response.getOutRequestNo()) || !payment.outTradeNo().equals(response.getOutTradeNo())
                || !payment.tradeNo().equals(response.getTradeNo()) || !matchesAmount(payment, response.getRefundAmount())) {
            throw gatewayError("支付宝退款查询回执与本次退款申请不一致");
        }
        return true;
    }

    public static boolean matchesAmount(AlipaySandboxPayment payment, String total) {
        if (total == null || total.length() > 32 || !total.matches("[0-9]+(\\.[0-9]{1,2})?")) {
            return false;
        }
        return amount(payment).compareTo(new BigDecimal(total)) == 0;
    }

    public boolean verifyNotification(Map<String, String> fields) {
        if (notifyUrl.isBlank() || !appId.equals(fields.get("app_id"))
                || !sellerId.equals(fields.get("seller_id")) || !"RSA2".equals(fields.get("sign_type"))
                || fields.getOrDefault("sign", "").isBlank()) {
            return false;
        }
        try {
            // SDK 可能从参数表移除签名相关字段，用副本验签。
            return AlipaySignature.rsaCheckV1(new HashMap<>(fields), publicKey, "UTF-8", "RSA2");
        } catch (AlipayApiException | IllegalArgumentException e) {
            log.warn("沙箱通知验签失败 requestId={} cause={}", MDC.get("requestId"), e.getClass().getSimpleName());
            return false;
        }
    }

    private static AlipaySandboxException sdkFailure(String operation, AlipaySandboxPayment payment, Exception e) {
        // SDK 的异常消息可能包含完整报文。保留异常类型、堆栈和根因，避开密钥与支付数据。
        log.error("支付宝{}异常 outTradeNo={} requestId={}", operation, payment.outTradeNo(),
                MDC.get("requestId"), diagnostic(e, 0));
        if (e instanceof AlipayApiException) {
            return gatewayError("支付宝沙箱" + operation + "失败，请稍后重试");
        }
        return new AlipaySandboxException(HttpStatus.INTERNAL_SERVER_ERROR, "PAYMENT_INTERNAL_ERROR",
                "支付处理异常，请凭请求编号核查");
    }

    private static String safeCode(String code) {
        return code != null && code.matches("[A-Za-z0-9._-]{1,80}") ? code : "UNKNOWN";
    }

    private static Throwable diagnostic(Throwable original, int depth) {
        Throwable nested = original.getCause();
        Throwable cause = nested == null || nested == original || depth >= 6 ? null : diagnostic(nested, depth + 1);
        var safe = new Exception(original.getClass().getName(), cause);
        safe.setStackTrace(original.getStackTrace());
        return safe;
    }

    private static BigDecimal amount(AlipaySandboxPayment payment) {
        return BigDecimal.valueOf(payment.amountCents(), 2);
    }

    private static AlipaySandboxException gatewayError(String message) {
        return new AlipaySandboxException(HttpStatus.BAD_GATEWAY, "ALIPAY_SANDBOX_ERROR", message);
    }

    private static String readKey(String file, String pemLabel, String setting) {
        try {
            if (file.isBlank()) {
                throw new IllegalArgumentException();
            }
            String key = Files.readString(Path.of(file))
                    .replace("-----BEGIN " + pemLabel + "-----", "")
                    .replace("-----END " + pemLabel + "-----", "")
                    .replaceAll("[\\s\\uFEFF]", "");
            byte[] der = Base64.getDecoder().decode(key);
            KeyFactory factory = KeyFactory.getInstance("RSA");
            if ("PRIVATE KEY".equals(pemLabel)) {
                factory.generatePrivate(new PKCS8EncodedKeySpec(der));
            } else {
                factory.generatePublic(new X509EncodedKeySpec(der));
            }
            return key;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("无法读取或解析支付宝沙箱 RSA2 密钥，请检查 " + setting);
        }
    }
}
