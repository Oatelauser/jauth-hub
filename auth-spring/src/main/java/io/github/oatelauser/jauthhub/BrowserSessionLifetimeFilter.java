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
    private final BrowserAccountSessions accounts;

    BrowserSessionLifetimeFilter(BrowserAccountSessions accounts) {
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpSession session = request.getSession(false);
        if (session != null
                && SecurityContextHolder.getContext().getAuthentication()
                        instanceof UsernamePasswordAuthenticationToken token
                && token.isAuthenticated()
                && !accounts.isCurrent(token, Instant.now())) {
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
            Object expiry = values.get(BrowserAccountSessions.SESSION_DEADLINE);
            Instant deadline =
                    expiry instanceof String time ? Instant.parse(time) : authenticatedAt.plus(SESSION_LIFETIME);
            return !authenticatedAt.isAfter(now) && now.isBefore(deadline);
        } catch (DateTimeParseException ex) {
            return false;
        }
    }
}
