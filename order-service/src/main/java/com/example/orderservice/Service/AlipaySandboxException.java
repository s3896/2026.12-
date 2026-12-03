package com.example.orderservice.Service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 支付接口的业务错误，前端可以按 code 区分处理。 */
public final class AlipaySandboxException extends ResponseStatusException {
    private final String code;

    public AlipaySandboxException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
