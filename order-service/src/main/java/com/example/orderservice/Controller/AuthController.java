package com.example.orderservice.Controller;

import com.example.orderservice.Service.AccountService;
import com.example.orderservice.Service.AvatarService;
import com.example.orderservice.security.MallPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthenticationManager authentication;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository tokens;
    private final AccountService accounts;
    private final AvatarService avatars;

    public AuthController(AuthenticationManager authentication, HttpSessionSecurityContextRepository contexts,
                          HttpSessionCsrfTokenRepository tokens, AccountService accounts, AvatarService avatars) {
        this.authentication = authentication;
        this.contexts = contexts;
        this.tokens = tokens;
        this.accounts = accounts;
        this.avatars = avatars;
    }

    @GetMapping("/csrf")
    public ResponseEntity<CsrfToken> csrf(CsrfToken token) {
        // 读取 token 会让 Spring Security 创建并保存本次会话的 CSRF 值。
        token.getToken();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(token);
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Login serviceInput, HttpServletRequest request,
                                   HttpServletResponse response) {
        String username = serviceInput.username();
        String password = serviceInput.password();
        try {
            if (!AccountService.validLoginUsername(username) || !AccountService.validCurrentPassword(password)) {
                throw new BadCredentialsException("Invalid login");
            }
            var authenticated = authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, password));
            establishSession(authenticated, request, response);
            return me((MallPrincipal) authenticated.getPrincipal());
        } catch (BadCredentialsException e) {
            return ResponseEntity.status(401).cacheControl(CacheControl.noStore())
                    .body(new OrderApiErrors.ErrorBody("LOGIN_FAILED", "用户名或密码不正确",
                            OrderApiErrors.requestId(request, response)));
        }
    }

    @PostMapping("/register")
    public ResponseEntity<AccountService.Profile> register(@RequestBody Registration input,
            HttpServletRequest request, HttpServletResponse response) {
        var account = accounts.register(input.username(), input.password());
        var principal = new MallPrincipal(account);
        principal.eraseCredentials();
        // 注册后复用现有会话创建逻辑，更换匿名会话 ID，并让浏览器重新获取 CSRF 令牌。
        establishSession(UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()),
                request, response);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(accounts.profile(account.userId()));
    }

    @GetMapping("/me")
    public ResponseEntity<AccountService.Profile> me(@AuthenticationPrincipal MallPrincipal user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(accounts.profile(user.userId()));
    }

    @PostMapping("/username")
    public ResponseEntity<AccountService.Profile> changeUsername(@AuthenticationPrincipal MallPrincipal user,
            @RequestBody UsernameUpdate update, HttpServletRequest request, HttpServletResponse response) {
        var updated = new MallPrincipal(accounts.changeUsername(user, update.username(), update.currentPassword()));
        updated.eraseCredentials();
        // 修改登录名后刷新当前会话身份，旧会话在下次请求时失效。
        establishSession(UsernamePasswordAuthenticationToken.authenticated(updated, null, updated.getAuthorities()),
                request, response);
        return me(updated);
    }

    @PostMapping("/password")
    public ResponseEntity<Void> changePassword(@AuthenticationPrincipal MallPrincipal user,
            @RequestBody PasswordUpdate update, HttpServletRequest request, HttpServletResponse response) {
        accounts.changePassword(user, update.currentPassword(), update.newPassword());
        new SecurityContextLogoutHandler().logout(request, response, SecurityContextHolder.getContext().getAuthentication());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping(value = "/avatar", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> avatar(@AuthenticationPrincipal MallPrincipal user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
                .body(avatars.read(user.userId()));
    }

    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AccountService.Profile> updateAvatar(@AuthenticationPrincipal MallPrincipal user,
            @RequestParam("file") MultipartFile file) {
        avatars.replace(user, file);
        return me(user);
    }

    private void establishSession(Authentication authenticated, HttpServletRequest request, HttpServletResponse response) {
        // 登录和身份变更都更换会话 ID 及 CSRF 令牌。
        new ChangeSessionIdAuthenticationStrategy().onAuthentication(authenticated, request, response);
        tokens.saveToken(null, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        contexts.saveContext(context, request, response);
    }

    public record Login(String username, String password) {}
    public record Registration(String username, String password) {}
    public record UsernameUpdate(String username, String currentPassword) {}
    public record PasswordUpdate(String currentPassword, String newPassword) {}
}
