package com.example.orderservice.security;

import com.example.orderservice.Controller.OrderApiErrors;
import com.example.orderservice.Mapper.MallUserMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class OrderSecurity {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    AuthenticationManager authenticationManager(MallUserMapper users, PasswordEncoder passwords) {
        var provider = new DaoAuthenticationProvider(username -> {
            var account = users.findByUsername(username);
            if (account == null) throw new UsernameNotFoundException("Unknown user");
            return new MallPrincipal(account);
        });
        provider.setPasswordEncoder(passwords);
        return new ProviderManager(provider);
    }

    @Bean
    HttpSessionSecurityContextRepository sessionContexts() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository csrfTokens() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, HttpSessionSecurityContextRepository contexts,
                            HttpSessionCsrfTokenRepository csrfTokens, JsonMapper json, MallUserMapper users) throws Exception {
        return http
                .securityContext(context -> context.securityContextRepository(contexts))
                .requestCache(AbstractHttpConfigurer::disable)
                .addFilterBefore(new CredentialVersionFilter(users), CsrfFilter.class)
                // 支付宝通知走 RSA2 验签，无浏览器会话。其他写请求仍校验会话中的 CSRF 令牌。
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens).ignoringRequestMatchers("/api/payments/alipay/notify"))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf", "/api/orders/ping", "/actuator/health/**",
                                "/actuator/prometheus").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/payments/alipay/notify").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/register").anonymous()
                        .requestMatchers(HttpMethod.GET, "/api/admin/orders").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/admin/orders/*/refund-review").hasRole("ADMIN")
                        .requestMatchers("/api/admin/products", "/api/admin/products/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/auth/me", "/api/auth/avatar").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/auth/username", "/api/auth/password", "/api/auth/avatar").authenticated()
                        .requestMatchers("/api/orders", "/api/orders/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, e) -> failure(json, request, response,
                                401, "LOGIN_REQUIRED", "请先登录"))
                        .accessDeniedHandler((request, response, e) -> {
                            boolean csrf = e instanceof org.springframework.security.web.csrf.CsrfException;
                            boolean authenticated = SecurityContextHolder.getContext().getAuthentication() != null
                                    && !(SecurityContextHolder.getContext().getAuthentication()
                                        instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
                            String path = request.getServletPath();
                            boolean publicAuth = "/api/auth/login".equals(path) || "/api/auth/register".equals(path);
                            if (csrf && !authenticated && !publicAuth) {
                                failure(json, request, response, 401, "LOGIN_REQUIRED", "请先登录");
                            } else {
                                failure(json, request, response, 403, csrf ? "CSRF_INVALID" : "FORBIDDEN",
                                        csrf ? "会话校验已失效，请重试" : "没有访问权限");
                            }
                        }))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .logoutSuccessHandler((request, response, auth) -> response.setStatus(204)))
                .build();
    }

    private static void failure(JsonMapper json, HttpServletRequest request, HttpServletResponse response,
                                int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        json.writeValue(response.getWriter(), new OrderApiErrors.ErrorBody(code, message,
                OrderApiErrors.requestId(request, response)));
    }
}
