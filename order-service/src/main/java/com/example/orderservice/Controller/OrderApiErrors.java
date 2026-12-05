package com.example.orderservice.Controller;

import com.example.orderservice.Service.AlipaySandboxException;
import com.example.orderservice.Service.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
//这个类的工作是把订单接口遇到的异常转换成前端能看懂的 HTTP 响应
/** 将订单和支付接口的异常转换为统一的 JSON 响应。 */
@RestControllerAdvice(assignableTypes = {OrderController.class, AlipaySandboxController.class, RefundController.class,
        AuthController.class, AdminOrderController.class, AdminProductController.class})
public class OrderApiErrors {
    private static final Logger log = LoggerFactory.getLogger(OrderApiErrors.class);
    private static final String TRACE_HEADER = "X-Request-ID";
//给给当前 HTTP 请求确定一个 requestId，并保证后面再调用时还能拿到同一个值
    public static String requestId(HttpServletRequest request, HttpServletResponse response) {
        // Controller 可能已经分配过编号，异常处理时沿用响应头中的同一个值。
        String id = response.getHeader(TRACE_HEADER);
        if (id == null) {
            // 优先接收调用方传来的编号，再为缺失或不合规的编号生成 UUID。
            id = request.getHeader(TRACE_HEADER);
            if (id == null || !id.matches("[A-Za-z0-9._-]{1,64}")) {
                id = UUID.randomUUID().toString();
            }
            response.setHeader(TRACE_HEADER, id);
        }
        return id;
    }

    // 业务代码用异常指定 HTTP 状态，这里再补上前端可以判断的业务错误码。
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorBody> applicationError(ResponseStatusException e, HttpServletRequest request,
                                                       HttpServletResponse response) {
        String code = switch (e.getStatusCode().value()) {
            case 400 -> "VALIDATION_ERROR";
            case 401 -> "LOGIN_REQUIRED";
            case 404 -> "NOT_FOUND";
            case 409 -> "IDEMPOTENCY_CONFLICT";
            case 502 -> "BAD_GATEWAY";
            default -> "SERVICE_UNAVAILABLE";
        };
        if (e instanceof AlipaySandboxException paymentError) {
            code = paymentError.code();
        }
        if (e instanceof AccountService.Problem accountError) {
            code = accountError.code();
        }
        if (e.getStatusCode().value() == 429) {
            response.setHeader("Retry-After", "4");
        }
        return ResponseEntity.status(e.getStatusCode())
                .body(new ErrorBody(code, e.getReason(), requestId(request, response)));
    }

    @ExceptionHandler(org.springframework.beans.factory.BeanCreationException.class)
    public ResponseEntity<ErrorBody> paymentConfigError(org.springframework.beans.factory.BeanCreationException e,
                                                        HttpServletRequest request, HttpServletResponse response) {
        String id = requestId(request, response);
        log.error("支付组件初始化失败 requestId={} cause={}", id, e.getMostSpecificCause().getClass().getName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorBody("PAYMENT_CONFIG_ERROR", "沙箱支付配置不可用，请检查订单服务配置", id));
    }

    // 请求体解析发生在 Controller 方法执行前，解析失败时由这里统一返回 400。
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorBody> invalidBody(HttpServletRequest request, HttpServletResponse response) {
        return ResponseEntity.badRequest()
                .body(new ErrorBody("VALIDATION_ERROR", "请检查请求体格式", requestId(request, response)));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorBody> invalidQuery(HttpServletRequest request, HttpServletResponse response) {
        return ResponseEntity.badRequest()
                .body(new ErrorBody("VALIDATION_ERROR", "查询参数格式不正确", requestId(request, response)));
    }

    // 数据库异常的详细原因留在服务端日志，前端收到带追踪编号的 503。
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ErrorBody> storageError(RuntimeException e, HttpServletRequest request,
                                                   HttpServletResponse response) {
        String id = requestId(request, response);
        log.warn("订单库操作失败 requestId={}", id, e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorBody("SERVICE_UNAVAILABLE", "订单服务暂时无法确认请求结果", id));
    }

    /** 错误响应体，包含稳定的错误码、提示和本次请求的追踪编号。 */
    public record ErrorBody(String code, String message, String requestId) {}
}
