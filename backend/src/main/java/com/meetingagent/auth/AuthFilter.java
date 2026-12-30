package com.meetingagent.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 轻量鉴权过滤器：
 *   - app.auth.enabled=false 时直接放行（零侵入）；
 *   - 开启后保护 /api/**、/sse、/mcp/**，支持 Header Bearer Token 或 URL ?token=（供音视频流、SSE、导出下载使用）。
 */
@Component
@Order(1)
@RequiredArgsConstructor
public class AuthFilter extends OncePerRequestFilter {

    private final AuthService authService;

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!authService.isEnabled()) {
            chain.doFilter(req, res);
            return;
        }
        String path = req.getRequestURI();
        boolean needsAuth = path.startsWith("/api/") || path.equals("/sse") || path.startsWith("/mcp/");
        if (!needsAuth || isPublicPath(path)) {
            attachIfPresent(req);
            try {
                chain.doFilter(req, res);
            } finally {
                AuthContext.clear();
            }
            return;
        }

        AuthContext.Principal principal = extractPrincipal(req);
        if (principal == null) {
            res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
            res.getWriter().write("{\"code\":401,\"message\":\"未登录或登录已过期\",\"data\":null}");
            return;
        }
        AuthContext.set(principal);
        try {
            chain.doFilter(req, res);
        } finally {
            AuthContext.clear();
        }
    }

    private void attachIfPresent(HttpServletRequest req) {
        AuthContext.Principal p = extractPrincipal(req);
        if (p != null) {
            AuthContext.set(p);
        }
    }

    private AuthContext.Principal extractPrincipal(HttpServletRequest req) {
        String auth = req.getHeader("Authorization");
        String token = null;
        if (StringUtils.hasText(auth) && auth.startsWith("Bearer ")) {
            token = auth.substring(7).trim();
        } else if (StringUtils.hasText(req.getParameter("token"))) {
            token = req.getParameter("token").trim();
        }
        return authService.verifyToken(token);
    }

    private static boolean isPublicPath(String path) {
        return path.equals("/api/auth/status")
                || path.equals("/api/auth/login")
                || path.equals("/api/auth/register");
    }
}
