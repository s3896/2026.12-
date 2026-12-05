package com.example.orderservice.Service;

import com.example.orderservice.Mapper.MallUserMapper;
import com.example.orderservice.Mapper.MallUserMapper.Account;
import com.example.orderservice.security.MallPrincipal;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Service
public class AccountService {
    private static final int USERNAME_MAX_LENGTH = 8;
    private static final int PASSWORD_MIN_LENGTH = 8;
    private final MallUserMapper users;
    private final PasswordEncoder passwords;
    private final AvatarService avatars;

    public AccountService(MallUserMapper users, PasswordEncoder passwords, AvatarService avatars) {
        this.users = users;
        this.passwords = passwords;
        this.avatars = avatars;
    }

    // 登录校验保留旧账号支持，注册和修改登录名使用新的长度上限。
    public static boolean validLoginUsername(String username) {
        return username != null && username.matches("[A-Za-z0-9_-]{1,64}");
    }

    public static boolean validCurrentPassword(String password) {
        return password != null && !password.isEmpty() && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    public static boolean validNewPassword(String password) {
        return validCurrentPassword(password) && password.codePointCount(0, password.length()) >= PASSWORD_MIN_LENGTH;
    }

    public Profile profile(String id) {
        var account = users.findById(id);
        if (account == null) throw sessionExpired();
        boolean uploadEnabled = avatars.enabled();
        String avatarUrl = uploadEnabled && AvatarService.avatarKey(account.avatarKey())
                ? "/api/auth/avatar?v=" + account.avatarKey().substring("avatars/".length()) : null;
        return new Profile(account.userId(), account.username(), account.displayName(), account.role(), avatarUrl, uploadEnabled);
    }

    public Account register(String username, String password) {
        requireNewUsername(username);
        if (!validNewPassword(password)) {
            throw new Problem(HttpStatus.BAD_REQUEST, "INVALID_NEW_PASSWORD", "密码至少 8 个字符，且不能超过 72 个 UTF-8 字节");
        }

        // 订单绑定稳定的用户 ID。角色由服务端指定，数据库唯一索引处理并发抢同一个用户名。
        var account = new Account(UUID.randomUUID().toString(), username, username, passwords.encode(password), "USER", 0, null);
        try {
            users.insert(account);
        } catch (DuplicateKeyException e) {
            throw usernameTaken();
        }
        return account;
    }

    public Account changeUsername(MallPrincipal user, String username, String currentPassword) {
        requireNewUsername(username);
        Account account = verifyPassword(user, currentPassword);
        if (username.equals(account.username())) return account;
        try {
            // 用户 ID 是订单归属，修改的是登录名。版本条件防止并发请求覆盖刚更新的凭证。
            requireChanged(users.changeUsername(user.userId(), user.credentialsVersion(), username));
        } catch (DuplicateKeyException e) {
            throw usernameTaken();
        }
        return new Account(account.userId(), username, account.displayName(), account.passwordHash(), account.role(),
                account.credentialsVersion() + 1, account.avatarKey());
    }

    public void changePassword(MallPrincipal user, String currentPassword, String newPassword) {
        if (!validNewPassword(newPassword)) {
            throw new Problem(HttpStatus.BAD_REQUEST, "INVALID_NEW_PASSWORD", "新密码至少 8 个字符，且不能超过 72 个 UTF-8 字节");
        }
        verifyPassword(user, currentPassword);
        if (newPassword.equals(currentPassword)) {
            throw new Problem(HttpStatus.BAD_REQUEST, "PASSWORD_UNCHANGED", "新密码需要与当前密码不同");
        }
        requireChanged(users.changePassword(user.userId(), user.credentialsVersion(), passwords.encode(newPassword)));
    }

    private Account verifyPassword(MallPrincipal user, String password) {
        var account = users.findById(user.userId());
        if (account == null || account.credentialsVersion() != user.credentialsVersion()) throw sessionExpired();
        if (!validCurrentPassword(password) || !passwords.matches(password, account.passwordHash())) {
            throw new Problem(HttpStatus.BAD_REQUEST, "CURRENT_PASSWORD_WRONG", "当前密码不正确");
        }
        return account;
    }

    private static void requireNewUsername(String username) {
        if (!validLoginUsername(username) || username.length() > USERNAME_MAX_LENGTH) {
            throw new Problem(HttpStatus.BAD_REQUEST, "INVALID_USERNAME", "用户名应为 1–8 位字母、数字、下划线或连字符");
        }
    }

    private static Problem usernameTaken() {
        return new Problem(HttpStatus.CONFLICT, "USERNAME_TAKEN", "该用户名已被使用");
    }

    private static void requireChanged(int rows) {
        if (rows != 1) throw sessionExpired();
    }

    private static Problem sessionExpired() {
        return new Problem(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "请重新登录");
    }

    public record Profile(String userId, String username, String displayName, String role, String avatarUrl,
                          boolean avatarUploadEnabled) {}

    public static final class Problem extends ResponseStatusException {
        private final String code;

        public Problem(HttpStatus status, String code, String message) {
            super(status, message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
