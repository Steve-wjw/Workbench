package com.aiworkbench.auth;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import com.aiworkbench.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    public static final String COOKIE = "WB_SESSION";
    private final AuthService service;
    private final boolean secure;

    public AuthController(AuthService service, @Value("${workbench.auth.secure-cookie:false}") boolean secure) {
        this.service = service;
        this.secure = secure;
    }

    @GetMapping("/auth/csrf")
    public Map<String, Object> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName(),
                "registrationEnabled", service.registrationEnabled());
    }

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public CurrentUser register(@Valid @RequestBody AuthModels.Registration request) {
        return service.register(request);
    }

    @PostMapping("/auth/login")
    public CurrentUser login(@Valid @RequestBody AuthModels.Credentials request, HttpServletRequest http,
                             HttpServletResponse response) {
        var login = service.login(request);
        if (login == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                "用户名或密码错误，或账号被停用/临时锁定");
        service.logout(token(http));
        cookie(response, login.token(), service.sessionHours() * 3600L);
        return login.user();
    }

    @GetMapping("/auth/me")
    public CurrentUser me() { return CurrentUser.get(); }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest request, HttpServletResponse response) {
        service.logout(token(request));
        cookie(response, "", 0);
    }

    @PostMapping("/auth/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@Valid @RequestBody AuthModels.PasswordChange request, HttpServletResponse response) {
        service.changePassword(request);
        cookie(response, "", 0);
    }

    @GetMapping("/users")
    public List<AuthService.UserRow> users() { return service.users(); }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public CurrentUser create(@Valid @RequestBody AuthModels.AdminCreate request) {
        AuthService.requireAdmin();
        return service.create(request.username(), request.password(), request.displayName(), request.role(), true);
    }

    @PatchMapping("/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void status(@PathVariable long id, @Valid @RequestBody AuthModels.UserStatus request) {
        service.status(id, request.status());
    }

    private void cookie(HttpServletResponse response, String value, long maxAge) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, value).path("/")
                .httpOnly(true).secure(secure).sameSite("Lax").maxAge(maxAge).build().toString());
    }

    static String token(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (var cookie : request.getCookies()) if (COOKIE.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }
}
