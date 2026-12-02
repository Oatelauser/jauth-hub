package io.github.oatelauser.jauthhub.example;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.web.filter.OncePerRequestFilter;

final class ExampleSessionLifetime extends OncePerRequestFilter {

    private static final Duration MAXIMUM_AGE = Duration.ofHours(12);
    private static final String DEADLINE = ExampleSessionLifetime.class.getName() + ".deadline";

    static AuthenticationSuccessHandler signInSucceeded() {
        var redirect = new SimpleUrlAuthenticationSuccessHandler("/dashboard");
        return (request, response, authentication) -> {
            request.getSession().setAttribute(DEADLINE, Instant.now().plus(MAXIMUM_AGE));
            redirect.onAuthenticationSuccess(request, response, authentication);
        };
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof OAuth2AuthenticationToken) {
            var session = request.getSession(false);
            if (session == null
                    || !(session.getAttribute(DEADLINE) instanceof Instant deadline)
                    || !Instant.now().isBefore(deadline)) {
                if (session != null) {
                    session.invalidate();
                }
                // The session contains both the browser identity and its server-side authorized client.
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }
}
