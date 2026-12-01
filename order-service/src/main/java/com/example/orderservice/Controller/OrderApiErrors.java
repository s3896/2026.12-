package com.example.orderservice.Controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestControllerAdvice(assignableTypes = OrderController.class)
public class OrderApiErrors {
    private static final Logger log = LoggerFactory.getLogger(OrderApiErrors.class);
    private static final String TRACE_HEADER = "X-Request-ID";

    static String requestId(HttpServletRequest request, HttpServletResponse response) {
        String id = response.getHeader(TRACE_HEADER);
        if (id == null) {
            id = request.getHeader(TRACE_HEADER);
            if (id == null || id.isBlank() || id.length() > 128) {
                id = UUID.randomUUID().toString();
            }
            response.setHeader(TRACE_HEADER, id);
        }
        return id;
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorBody> applicationError(ResponseStatusException e, HttpServletRequest request,
                                                       HttpServletResponse response) {
        String code = switch (e.getStatusCode().value()) {
            case 400 -> "VALIDATION_ERROR";
            case 401 -> "DEMO_USER_REQUIRED";
            case 404 -> "NOT_FOUND";
            case 409 -> "IDEMPOTENCY_CONFLICT";
            case 502 -> "BAD_GATEWAY";
            default -> "SERVICE_UNAVAILABLE";
        };
        return ResponseEntity.status(e.getStatusCode())
                .body(new ErrorBody(code, e.getReason(), requestId(request, response)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorBody> invalidBody(HttpServletRequest request, HttpServletResponse response) {
        return ResponseEntity.badRequest()
                .body(new ErrorBody("VALIDATION_ERROR", "请检查下单请求体", requestId(request, response)));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ErrorBody> storageError(DataAccessException e, HttpServletRequest request,
                                                   HttpServletResponse response) {
        String id = requestId(request, response);
        log.warn("订单库操作失败 requestId={}", id, e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorBody("SERVICE_UNAVAILABLE", "订单服务暂时无法确认请求结果", id));
    }

    public record ErrorBody(String code, String message, String requestId) {}
}
