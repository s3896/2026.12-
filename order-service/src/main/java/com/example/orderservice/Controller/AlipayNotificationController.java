package com.example.orderservice.Controller;

import com.example.orderservice.Service.AlipaySandboxException;
import com.example.orderservice.Service.AlipaySandboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;

@RestController
@ConditionalOnProperty(name = "alipay.sandbox.enabled", havingValue = "true")
public class AlipayNotificationController {
    private static final Logger log = LoggerFactory.getLogger(AlipayNotificationController.class);
    private final AlipaySandboxService payments;

    public AlipayNotificationController(AlipaySandboxService payments) {
        this.payments = payments;
    }

    @PostMapping(path = "/api/payments/alipay/notify", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_PLAIN_VALUE)
    public String receive(@RequestParam MultiValueMap<String, String> form, HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return "failure";
        }
        // 同名字段只接受一个值，保证参与验签和参与入账的是同一份参数。
        var fields = new HashMap<String, String>();
        for (var field : form.entrySet()) {
            if (field.getValue().size() != 1 || field.getValue().get(0) == null) {
                return "failure";
            }
            fields.put(field.getKey(), field.getValue().get(0));
        }
        try {
            return payments.receiveNotification(fields) ? "success" : "failure";
        } catch (AlipaySandboxException e) {
            log.warn("沙箱支付通知未确认 requestId={} code={}", MDC.get("requestId"), e.code());
            return "failure";
        }
    }
}
