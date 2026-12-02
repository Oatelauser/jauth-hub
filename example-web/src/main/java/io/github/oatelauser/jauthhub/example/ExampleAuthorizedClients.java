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
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.WebUtils;

@Component
final class ExampleAuthorizedClients {

    static final Duration REFRESH_MARGIN = Duration.ofSeconds(15);
    private static final Access REAUTHORIZE = new Access(Status.REAUTHORIZE, null);
    private static final Access RENEWAL_UNCONFIRMED = new Access(Status.RENEWAL_UNCONFIRMED, null);

    private final OAuth2AuthorizedClientRepository repository;
    private final RefreshTokenOAuth2AuthorizedClientProvider refresh;

    ExampleAuthorizedClients(
            OAuth2AuthorizedClientRepository repository, RefreshTokenOAuth2AuthorizedClientProvider refresh) {
        this.repository = repository;
        this.refresh = refresh;
    }

    Access access(OAuth2AuthenticationToken authentication, HttpServletRequest request, HttpServletResponse response) {
        var session = request.getSession(false);
        Access result = REAUTHORIZE;
        if (session != null) {
            try {
                var mutex = WebUtils.getSessionMutex(session);
                synchronized (mutex) {
                    result = loadOrRefresh(authentication, new BoundSessionRequest(request, mutex), response);
                    if (result.client() != null) {
                        return result;
                    }
                    session.invalidate();
                }
            } catch (IllegalStateException invalidated) {
                // Logout or expiry can invalidate the original session during the token request.
                result = REAUTHORIZE;
            }
        }
        SecurityContextHolder.clearContext();
        return result;
    }

    private Access loadOrRefresh(
            OAuth2AuthenticationToken authentication, HttpServletRequest request, HttpServletResponse response) {
        String registrationId = authentication.getAuthorizedClientRegistrationId();
        // Another tab may have completed the rotation while this request waited for the session mutex.
        OAuth2AuthorizedClient client = repository.loadAuthorizedClient(registrationId, authentication, request);
        if (client == null || !authentication.getName().equals(client.getPrincipalName())) {
            return REAUTHORIZE;
        }
        if (isUsable(client)) {
            return new Access(Status.READY, client);
        }
        if (client.getRefreshToken() == null) {
            return REAUTHORIZE;
        }
        // Once sent, the old refresh token may have been consumed even if the response never arrives.
        repository.removeAuthorizedClient(registrationId, authentication, request, response);
        var successor = rotate(client, authentication);
        if (successor.client() != null) {
            repository.saveAuthorizedClient(successor.client(), authentication, request, response);
        }
        return successor;
    }

    private Access rotate(OAuth2AuthorizedClient client, OAuth2AuthenticationToken authentication) {
        try {
            var successor = refresh.authorize(OAuth2AuthorizationContext.withAuthorizedClient(client)
                    .principal(authentication)
                    .build());
            return isRotated(client, successor) ? new Access(Status.READY, successor) : RENEWAL_UNCONFIRMED;
        } catch (OAuth2AuthorizationException failure) {
            return OAuth2ErrorCodes.INVALID_GRANT.equals(failure.getError().getErrorCode())
                    ? REAUTHORIZE
                    : RENEWAL_UNCONFIRMED;
        } catch (RestClientException | IllegalArgumentException failure) {
            // The issuer may already have consumed the old token. Any uncertain response requires a new grant.
            return RENEWAL_UNCONFIRMED;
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

    record Access(Status status, OAuth2AuthorizedClient client) {}

    enum Status {
        /** The session holds a currently usable token. */
        READY,
        /** The session cannot renew the current grant. */
        REAUTHORIZE,
        /** The old refresh token may have been consumed. */
        RENEWAL_UNCONFIRMED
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
