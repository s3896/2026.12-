package com.example.orderservice.security;

import com.example.orderservice.Mapper.MallUserMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 凭证变更后，其他会话在收到下一次请求时失效。 */
final class CredentialVersionFilter extends OncePerRequestFilter {
    private final MallUserMapper users;

    CredentialVersionFilter(MallUserMapper users) {
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof MallPrincipal user) {
            Long version;
            try {
                version = users.credentialsVersion(user.userId());
            } catch (DataAccessException e) {
                logger.warn("无法核对当前会话版本", e);
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
            if (version == null || version != user.credentialsVersion()) {
                new SecurityContextLogoutHandler().logout(request, response, authentication);
            }
        }
        chain.doFilter(request, response);
    }
}
