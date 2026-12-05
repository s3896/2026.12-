package com.example.orderservice.security;

import com.example.orderservice.Mapper.MallUserMapper;
import com.example.orderservice.Mapper.MallUserMapper.Account;
import com.example.orderservice.Service.AccountService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 一次性生成实训账号。显式配置密码，已有账号不覆盖。 */
@Component
@ConditionalOnProperty(name = "mall.auth.bootstrap", havingValue = "true")
public class BootstrapAccounts implements ApplicationRunner {
    private final MallUserMapper users;
    private final PasswordEncoder encoder;
    private final Environment env;

    public BootstrapAccounts(MallUserMapper users, PasswordEncoder encoder, Environment env) {
        this.users = users;
        this.encoder = encoder;
        this.env = env;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seed("demo-001", "buyer1", "买家一", "USER", "MALL_BUYER1_PASSWORD");
        seed("demo-002", "buyer2", "买家二", "USER", "MALL_BUYER2_PASSWORD");
        seed("admin-001", "admin", "商城管理员", "ADMIN", "MALL_ADMIN_PASSWORD");
    }

    private void seed(String id, String login, String name, String role, String variable) {
        // 已初始化的账号可以改登录名。按稳定用户 ID 找到后，不再重新创建旧登录名。
        if (users.findById(id) != null) return;
        var existing = users.findByUsername(login);
        if (existing != null) {
            if (!id.equals(existing.userId()) || !role.equals(existing.role())) {
                throw new IllegalStateException("预设实训账号与现有账号冲突：" + login);
            }
            return;
        }
        String password = env.getProperty(variable, "");
        if (!AccountService.validNewPassword(password)) {
            throw new IllegalStateException("请为 " + variable + " 设置至少 8 字符且最多 72 字节的密码");
        }
        users.insert(new Account(id, login, name, encoder.encode(password), role, 0, null));
    }
}
