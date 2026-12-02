package io.github.oatelauser.jauthhub;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2ErrorAuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
final class ProtocolRequestQuota {

    private static final String TEMPORARILY_UNAVAILABLE = "temporarily_unavailable";
    private final RequestRateLimits limits;
    private final RateLimitPolicy policy;
    private final OAuth2ErrorAuthenticationFailureHandler errors = new OAuth2ErrorAuthenticationFailureHandler();

    ProtocolRequestQuota(RequestRateLimits limits, RateLimitPolicy policy) {
        this.limits = limits;
        this.policy = policy;
    }

    BrowserProtocolRateLimitFilter browserAndPeerFilter() {
        return new BrowserProtocolRateLimitFilter(limits, policy);
    }

    /** Invoked only with the authenticated registration, before a protocol transaction begins. */
    void require(Endpoint endpoint, String clientId) {
        int maximum = switch (endpoint) {
            case TOKEN -> policy.tokenClient();
            case INTROSPECTION -> policy.introspectionClient();
            case REVOCATION -> policy.revocationClient();
        };
        var attempt = limits.take("client:" + endpoint.name() + ":" + clientId, maximum);
        if (!attempt.accepted()) {
            throw new QuotaExceededException(attempt);
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return;
        }
        var response = attributes.getResponse();
        if (response != null) {
            RateLimitResponses.quota(response, attempt);
        }
    }

    void onFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure)
            throws IOException, ServletException {
        if (failure instanceof QuotaExceededException exceeded) {
            RateLimitResponses.reject(response, exceeded.attempt, true);
            return;
        }
        errors.onAuthenticationFailure(request, response, failure);
    }

    enum Endpoint {
        /** Authorization code and refresh token exchanges share the client token quota. */
        TOKEN,
        /** Resource API validation has its own quota. */
        INTROSPECTION,
        /** Revocation callers have a separate quota so token traffic does not delay revocation. */
        REVOCATION
    }

    private static final class QuotaExceededException extends OAuth2AuthenticationException {
        private static final long serialVersionUID = 1L;
        private final transient RequestRateLimits.Attempt attempt;

        private QuotaExceededException(RequestRateLimits.Attempt attempt) {
            super(TEMPORARILY_UNAVAILABLE);
            this.attempt = attempt;
        }
    }
}
