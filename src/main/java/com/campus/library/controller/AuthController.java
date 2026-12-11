package com.campus.library.controller;

import com.campus.library.dto.LoginRequest;
import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.PublicApi;
import com.campus.library.security.RequireAction;
import com.campus.library.security.SessionCsrf;
import com.campus.library.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DU-01 身份认证接口：登录、退出、当前会话校验。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final SessionCsrf sessionCsrf;

    public AuthController(AuthService authService, SessionCsrf sessionCsrf) {
        this.authService = authService;
        this.sessionCsrf = sessionCsrf;
    }

    @GetMapping("/csrf")
    @PublicApi
    public Map<String, String> csrf(HttpServletRequest request) {
        return Map.of("csrf_token", sessionCsrf.currentToken(request.getSession()));
    }

    @PostMapping("/login")
    @PublicApi
    public Map<String, Object> login(@Valid @RequestBody LoginRequest req, HttpServletRequest request) {
        AuthService.AuthContext ctx = authService.login(req.loginName(), req.password());
        HttpSession session = request.getSession();
        request.changeSessionId();
        String token = sessionCsrf.rotateToken(session);
        session.setAttribute(AuthService.SESSION_USER_ID, ctx.actorId());

        Map<String, Object> body = toSessionView(ctx);
        body.put("csrf_token", token);
        return body;
    }

    @PostMapping("/logout")
    @PublicApi
    public Map<String, Object> logout(HttpServletRequest request) {
        authService.logout(request.getSession(false));
        return Map.of("status", "ok");
    }

    @GetMapping("/me")
    @RequireAction(AuthService.Action.VIEW_SESSION)
    public Map<String, Object> me(HttpServletRequest request) {
        return toSessionView(AuthInterceptor.currentContext(request));
    }

    private Map<String, Object> toSessionView(AuthService.AuthContext ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user_id", ctx.actorId());
        body.put("login_name", ctx.loginName());
        body.put("role", ctx.role());
        body.put("major_id", ctx.majorId());
        body.put("display_code", ctx.displayCode());
        return body;
    }
}
