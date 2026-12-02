package io.github.oatelauser.jauthhub;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

final class BrowserAuthorizationFilter extends OncePerRequestFilter {

    private static final PathPatternRequestMatcher AUTHORIZATION_GET =
            BrowserAuthorizationJourney.matcher(HttpMethod.GET);
    private static final PathPatternRequestMatcher AUTHORIZATION_POST =
            BrowserAuthorizationJourney.matcher(HttpMethod.POST);

    private final AuthServerProperties properties;

    BrowserAuthorizationFilter(AuthServerProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (AUTHORIZATION_GET.matches(request)) {
            handleAuthorizationRequest(request, response, chain);
            return;
        }
        if (AUTHORIZATION_POST.matches(request)
                && !BrowserAuthorizationJourney.permitsConsent(request, request.getParameter("state"))) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"invalid_request\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    private void handleAuthorizationRequest(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var authorizationRequest = BrowserAuthorizationJourney.prepareRequest(request);
        if (authorizationRequest == null) {
            BrowserAuthorizationJourney.redirect(response, BrowserAuthorizationJourney.Page.EXPIRED);
            return;
        }
        chain.doFilter(authorizationRequest, new HttpServletResponseWrapper(response) {
            @Override
            public void sendRedirect(String location) throws IOException {
                BrowserAuthorizationJourney.rememberConsent(request, location, properties);
                super.sendRedirect(location);
            }
        });
    }
}
