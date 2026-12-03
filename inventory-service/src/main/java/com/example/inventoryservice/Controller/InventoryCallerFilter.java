package com.example.inventoryservice.Controller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 在解析请求体之前鉴别库存写操作的调用方。商品查询仍使用公共接口。 */
@Configuration(proxyBeanMethods = false)
public class InventoryCallerFilter {
    @Bean
    FilterRegistrationBean<OncePerRequestFilter> requireInventoryCaller(
            @Value("${inventory.internal.token}") String token, ObjectMapper json) {
        byte[] expected = token.getBytes(StandardCharsets.US_ASCII);
        boolean configured = token.matches("[A-Za-z0-9_-]{32,128}");
        var filter = new OncePerRequestFilter() {
            @Override
            protected boolean shouldNotFilter(HttpServletRequest request) {
                return !"POST".equals(request.getMethod());
            }

            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                String given = request.getHeader("X-Inventory-Token");
                if (configured && given != null && given.matches("[A-Za-z0-9_-]{32,128}")
                        && MessageDigest.isEqual(expected, given.getBytes(StandardCharsets.US_ASCII))) {
                    chain.doFilter(request, response);
                    return;
                }
                String requestId = InventoryApiErrors.requestId(request, response);
                response.setStatus(configured ? HttpServletResponse.SC_UNAUTHORIZED
                        : HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                response.setContentType("application/json;charset=UTF-8");
                json.writeValue(response.getOutputStream(), new InventoryApiErrors.ErrorBody(
                        configured ? "INVENTORY_CALLER_UNAUTHORIZED" : "INVENTORY_AUTH_UNAVAILABLE",
                        configured ? "库存接口需要订单服务凭证" : "库存接口凭证未配置或格式不合法", requestId));
            }
        };
        // 为整个内部库存命名空间注册过滤器，后续新增写接口也使用同一规则。
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(filter);
        registration.addUrlPatterns("/internal/inventory/*");
        return registration;
    }
}
