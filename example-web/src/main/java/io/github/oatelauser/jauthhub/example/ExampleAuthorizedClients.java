package io.github.oatelauser.jauthhub.example;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizationContext;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.RefreshTokenOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.WebUtils;

@Component
final class ExampleAuthorizedClients {

    static final Duration REFRESH_MARGIN = Duration.ofSeconds(15);

    private final OAuth2AuthorizedClientRepository repository;
    private final RefreshTokenOAuth2AuthorizedClientProvider refresh;

    ExampleAuthorizedClients(
            OAuth2AuthorizedClientRepository repository, RefreshTokenOAuth2AuthorizedClientProvider refresh) {
        this.repository = repository;
        this.refresh = refresh;
    }

    OAuth2AuthorizedClient access(
            OAuth2AuthenticationToken authentication, HttpServletRequest request, HttpServletResponse response) {
        var session = request.getSession(false);
        if (session != null) {
            try {
                var mutex = WebUtils.getSessionMutex(session);
                synchronized (mutex) {
                    var client = loadOrRefresh(authentication, new BoundSessionRequest(request, mutex), response);
                    if (client != null) {
                        return client;
                    }
                    session.invalidate();
                }
            } catch (IllegalStateException invalidated) {
                // Logout or expiry can invalidate the original session during the token request.
                SecurityContextHolder.clearContext();
                return null;
            }
        }
        SecurityContextHolder.clearContext();
        return null;
    }

    private OAuth2AuthorizedClient loadOrRefresh(
            OAuth2AuthenticationToken authentication, HttpServletRequest request, HttpServletResponse response) {
        String registrationId = authentication.getAuthorizedClientRegistrationId();
        // Another tab may have completed the rotation while this request waited for the session mutex.
        OAuth2AuthorizedClient client = repository.loadAuthorizedClient(registrationId, authentication, request);
        if (client == null || !authentication.getName().equals(client.getPrincipalName())) {
            return null;
        }
        if (isUsable(client)) {
            return client;
        }
        if (client.getRefreshToken() == null) {
            return null;
        }
        // Once sent, the old refresh token may have been consumed even if the response never arrives.
        repository.removeAuthorizedClient(registrationId, authentication, request, response);
        var successor = rotate(client, authentication);
        if (successor != null) {
            repository.saveAuthorizedClient(successor, authentication, request, response);
        }
        return successor;
    }

    private OAuth2AuthorizedClient rotate(OAuth2AuthorizedClient client, OAuth2AuthenticationToken authentication) {
        try {
            var successor = refresh.authorize(OAuth2AuthorizationContext.withAuthorizedClient(client)
                    .principal(authentication)
                    .build());
            return isRotated(client, successor) ? successor : null;
        } catch (OAuth2AuthorizationException | RestClientException | IllegalArgumentException failure) {
            // A response body can contain credentials. Keep this failure private and require sign-in.
            return null;
        }
    }

    private static boolean isUsable(OAuth2AuthorizedClient client) {
        var expiry = client.getAccessToken().getExpiresAt();
        if (expiry == null) {
            return false;
        }
        var now = Instant.now();
        if (!now.isBefore(expiry)) {
            return false;
        }
        // A short-lived successor can be inside the usual margin immediately after rotation.
        var issued = client.getAccessToken().getIssuedAt();
        boolean justRotated = issued != null && now.isBefore(issued.plus(REFRESH_MARGIN));
        return client.getRefreshToken() == null
                || justRotated
                || !now.plus(REFRESH_MARGIN).isAfter(expiry);
    }

    private static boolean isRotated(OAuth2AuthorizedClient current, OAuth2AuthorizedClient successor) {
        if (successor == null) {
            return false;
        }
        var previous = current.getRefreshToken();
        var replacement = successor.getRefreshToken();
        if (previous == null || replacement == null) {
            return false;
        }
        // Spring preserves the previous refresh token if the response omits it.
        var expiry = successor.getAccessToken().getExpiresAt();
        return !previous.getTokenValue().equals(replacement.getTokenValue())
                && expiry != null
                && Instant.now().isBefore(expiry);
    }

    private static final class BoundSessionRequest extends HttpServletRequestWrapper {

        private final Object mutex;

        private BoundSessionRequest(HttpServletRequest request, Object mutex) {
            super(request);
            this.mutex = mutex;
        }

        @Override
        public HttpSession getSession() {
            return getSession(false);
        }

        @Override
        public HttpSession getSession(boolean create) {
            // Saving a rotated token must never recreate a session that logged out during the exchange.
            var session = super.getSession(false);
            if (session == null || WebUtils.getSessionMutex(session) != mutex) {
                throw new IllegalStateException("The authorized client's session is no longer active");
            }
            return session;
        }
    }
}
