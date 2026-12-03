package com.example.orderservice.client;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayTradePagePayModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.example.orderservice.Service.AlipaySandboxException;
import com.example.orderservice.pojo.AlipaySandboxPayment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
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

/** 签发沙箱收银台链接，并通过支付宝官方 SDK 查询交易状态。 */
@Component
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class AlipaySandboxClient {
    private static final String GATEWAY = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";
    private static final DateTimeFormatter ALIPAY_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private final AlipayClient client;

    public AlipaySandboxClient(
            @Value("${alipay.sandbox.app-id}") String appId,
            @Value("${alipay.sandbox.private-key-file}") String privateKeyFile,
            @Value("${alipay.sandbox.public-key-file}") String publicKeyFile
    ) {
        if (!appId.matches("[0-9]+")) {
            throw new IllegalStateException("请配置有效的支付宝沙箱 APPID（ALIPAY_SANDBOX_APP_ID）");
        }
        AlipayConfig config = new AlipayConfig();
        config.setServerUrl(GATEWAY);
        config.setAppId(appId);
        config.setPrivateKey(readKey(privateKeyFile, "PRIVATE KEY", "ALIPAY_SANDBOX_PRIVATE_KEY_FILE"));
        config.setAlipayPublicKey(readKey(publicKeyFile, "PUBLIC KEY", "ALIPAY_SANDBOX_PUBLIC_KEY_FILE"));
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
        try {
            // GET 模式由 SDK 本地生成已签名的收银台 URL。
            String url = client.pageExecute(request, "GET").getBody();
            if (url != null && url.startsWith(GATEWAY + "?")) {
                return url;
            }
        } catch (AlipayApiException e) {
            throw gatewayError("生成支付宝沙箱收银台链接失败");
        }
        throw gatewayError("支付宝 SDK 返回了无效的收银台链接");
    }

    /** 有可信支付结果时返回支付宝交易号，等待买家付款时返回 null。 */
    public String queryPaidTrade(AlipaySandboxPayment payment) {
        AlipayTradeQueryModel model = new AlipayTradeQueryModel();
        model.setOutTradeNo(payment.outTradeNo());
        AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
        request.setBizModel(model);
        AlipayTradeQueryResponse response;
        try {
            // SDK 使用配置中的支付宝公钥验证成功响应的签名。
            response = client.execute(request);
        } catch (AlipayApiException | RuntimeException e) {
            // SDK 在响应无法解析或验签资料缺失时也可能抛出未检查异常。
            throw gatewayError("支付宝沙箱查单失败，请检查沙箱配置或稍后再试");
        }
        if (response == null) {
            throw gatewayError("支付宝沙箱未返回查单结果");
        }
        if (!response.isSuccess()) {
            if ("40004".equals(response.getCode()) && "ACQ.TRADE_NOT_EXIST".equals(response.getSubCode())) {
                return null;
            }
            throw gatewayError("支付宝沙箱暂时无法确认该交易");
        }
        if (!payment.outTradeNo().equals(response.getOutTradeNo()) || !matchesAmount(payment, response)) {
            throw gatewayError("支付宝沙箱返回的订单号或金额与本地记录不一致");
        }
        String status = response.getTradeStatus();
        if ("WAIT_BUYER_PAY".equals(status)) {
            return null;
        }
        if ("TRADE_CLOSED".equals(status)) {
            throw new AlipaySandboxException(HttpStatus.CONFLICT, "PAYMENT_CLOSED", "支付宝沙箱交易已关闭");
        }
        String tradeNo = response.getTradeNo();
        if (("TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status))
                && tradeNo != null && tradeNo.matches("[0-9]{1,64}")) {
            return tradeNo;
        }
        throw gatewayError("支付宝沙箱返回了无法确认的交易状态");
    }

    private static boolean matchesAmount(AlipaySandboxPayment payment, AlipayTradeQueryResponse response) {
        String total = response.getTotalAmount();
        if (total == null || total.length() > 32 || !total.matches("[0-9]+(\\.[0-9]{1,2})?")) {
            return false;
        }
        return amount(payment).compareTo(new BigDecimal(total)) == 0;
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
