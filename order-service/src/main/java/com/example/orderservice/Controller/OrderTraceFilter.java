package com.example.orderservice.Controller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 统一入口校验链路编号，支付 SDK 和事务提交日志沿用同一编号。 */
@Component
public class OrderTraceFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(OrderTraceFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try (var ignored = MDC.putCloseable("requestId", OrderApiErrors.requestId(request, response))) {
            chain.doFilter(request, response);
            log.info("订单服务已处理请求 method={} status={}", request.getMethod(), response.getStatus());
        }
    }
}
