package io.github.oatelauser.jauthhub;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class BrowserSessionLifetimeFilter extends OncePerRequestFilter {

    static final String AUTH_TIME = "authTime";
    private static final Duration SESSION_LIFETIME = Duration.ofHours(12);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpSession session = request.getSession(false);
        if (session != null
                && SecurityContextHolder.getContext().getAuthentication()
                        instanceof UsernamePasswordAuthenticationToken token
                && token.isAuthenticated()
                && !isLive(token.getDetails(), Instant.now())) {
            session.invalidate();
            SecurityContextHolder.clearContext();
        }
        chain.doFilter(request, response);
    }

    static boolean isLive(Object details, Instant now) {
        if (!(details instanceof Map<?, ?> values) || !(values.get(AUTH_TIME) instanceof String timestamp)) {
            return false;
        }
        try {
            Instant authenticatedAt = Instant.parse(timestamp);
            return !authenticatedAt.isAfter(now) && now.isBefore(authenticatedAt.plus(SESSION_LIFETIME));
        } catch (DateTimeParseException ex) {
            return false;
        }
    }
}
