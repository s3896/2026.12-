package com.example.inventoryservice.Controller;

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

/** 库存日志保留原请求编号，Micrometer 补充当前 traceId 和 spanId。 */
@Component
public class InventoryTraceFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(InventoryTraceFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try (var ignored = MDC.putCloseable("requestId", InventoryApiErrors.requestId(request, response))) {
            chain.doFilter(request, response);
            log.info("库存服务已处理请求 method={} status={}", request.getMethod(), response.getStatus());
        }
    }
}
