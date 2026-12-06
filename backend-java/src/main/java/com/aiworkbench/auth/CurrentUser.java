package com.aiworkbench.auth;

import com.aiworkbench.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;

public record CurrentUser(long id, String username, String displayName, String role, boolean mustChangePassword) {
    public boolean admin() {
        return "ADMIN".equals(role);
    }

    public static CurrentUser get() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof CurrentUser user) return user;
        throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "请先登录");
    }
}
