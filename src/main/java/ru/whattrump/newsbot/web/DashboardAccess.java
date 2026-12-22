package ru.whattrump.newsbot.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

@Component
public final class DashboardAccess extends OncePerRequestFilter {
    private final String expected;

    public DashboardAccess(@Value("${dashboard.password:}") String password) {
        expected = password.isBlank() ? "" : "Basic " + Base64.getEncoder()
                .encodeToString(("editor:" + password).getBytes(StandardCharsets.UTF_8));
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                               FilterChain chain) throws IOException, ServletException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        String host = request.getHeader("Host");
        if (host == null || !host.matches("(?i)(localhost|127\\.0\\.0\\.1|\\[::1\\])(:[0-9]{1,5})?")) {
            response.sendError(403);
            return;
        }
        if (expected.isEmpty()) {
            response.sendError(503);
            return;
        }
        String supplied = request.getHeader("Authorization");
        if (supplied == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                supplied.getBytes(StandardCharsets.US_ASCII))) {
            response.setHeader("WWW-Authenticate", "Basic realm=\"NewsBot dashboard\"");
            response.sendError(401);
            return;
        }
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) {
            String origin = request.getHeader("Origin");
            if (!"1".equals(request.getHeader("X-NewsBot-Action")) ||
                    origin != null && !origin.equals(request.getScheme()+"://"+host)) {
                response.sendError(403);
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
