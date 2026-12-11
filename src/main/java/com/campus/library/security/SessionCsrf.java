package com.campus.library.security;

import com.campus.library.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class SessionCsrf {

    private static final String ATTR_TOKEN = SessionCsrf.class.getName() + ".token";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final String TOKEN_HEADER = "X-CSRF-Token";

    private final SecureRandom random = new SecureRandom();

    public String currentToken(HttpSession session) {
        synchronized (session) {
            if (session.getAttribute(ATTR_TOKEN) instanceof String token) {
                return token;
            }
            return rotateToken(session);
        }
    }

    public String rotateToken(HttpSession session) {
        synchronized (session) {
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            session.setAttribute(ATTR_TOKEN, token);
            return token;
        }
    }

    public void verifyWrite(HttpServletRequest request) {
        if (SAFE_METHODS.contains(request.getMethod())) {
            return;
        }
        HttpSession session = request.getSession(false);
        String presented = request.getHeader(TOKEN_HEADER);
        if (session == null
                || presented == null
                || !(session.getAttribute(ATTR_TOKEN) instanceof String expected)
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8),
                        presented.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CSRF_INVALID", "请求校验失败，请刷新页面后重试");
        }
    }
}
