package com.aiworkbench.auth;

import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** Explicit actor for pre-V2 repository unit tests; permission behavior is covered by V2IntegrationTest. */
public final class TestIdentity {
    private TestIdentity() {}
    public static void admin() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new CurrentUser(1, "admin", "Admin", "ADMIN", false), null, List.of()));
    }
    public static void clear() { SecurityContextHolder.clearContext(); }
}
