package com.example.orderservice.security;

import com.example.orderservice.Mapper.MallUserMapper.Account;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import java.util.List;

public final class MallPrincipal extends User {
    private final String userId;
    private final long credentialsVersion;

    public MallPrincipal(Account account) {
        super(account.username(), account.passwordHash(), List.of(new SimpleGrantedAuthority("ROLE_" + account.role())));
        userId = account.userId();
        credentialsVersion = account.credentialsVersion();
    }

    public String userId() {
        return userId;
    }

    public long credentialsVersion() {
        return credentialsVersion;
    }

}
