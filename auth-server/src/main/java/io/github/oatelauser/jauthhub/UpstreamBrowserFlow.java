package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

@Component
final class UpstreamBrowserFlow {

    private static final String PREFIX = UpstreamBrowserFlow.class.getName() + ".";
    private static final String BINDING = PREFIX + "BINDING";
    private static final String ATTEMPT = PREFIX + "ATTEMPT";
    private static final String SIGNUP = PREFIX + "SIGNUP";
    private static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final Duration BINDING_PROOF_LIFETIME = Duration.ofMinutes(5);

    private final UpstreamCatalog catalog;
    private final UpstreamAccounts accounts;
    private final BrowserAccountSessions browserAccounts;
    private final MfaBrowserFlow mfa;

    UpstreamBrowserFlow(
            UpstreamCatalog catalog,
            UpstreamAccounts accounts,
            BrowserAccountSessions browserAccounts,
            MfaBrowserFlow mfa) {
        this.catalog = catalog;
        this.accounts = accounts;
        this.browserAccounts = browserAccounts;
        this.mfa = mfa;
    }

    void authorizeBinding(HttpServletRequest request, String providerId, Authentication authentication) {
        request.getSession(true)
                .setAttribute(
                        BINDING,
                        new BindingIntent(
                                providerId,
                                authentication.getName(),
                                Instant.now().plus(BINDING_PROOF_LIFETIME),
                                BrowserAccountSessions.version(authentication)));
    }

    boolean begin(HttpServletRequest request, String providerId, String state, long version) {
        if (state == null || !matchesConfiguration(providerId, version)) {
            return false;
        }
        var session = request.getSession(true);
        var currentId = browserAccounts.currentId(request);
        var binding = takeAttribute(session, BINDING, BindingIntent.class);
        var now = Instant.now();
        if (currentId == null && binding != null) {
            return false;
        }
        Instant expires = now.plus(LIFETIME);
        if (currentId != null) {
            if (binding == null || !matchesBinding(binding, providerId, currentId, now)) {
                return false;
            }
            expires = binding.expiresAt();
        }
        session.removeAttribute(SIGNUP);
        boolean remember = "true".equals(request.getParameter("remember"));
        long accountVersion = binding == null ? -1 : binding.accountVersion();
        session.setAttribute(
                ATTEMPT, new Attempt(providerId, state, currentId, expires, remember, version, accountVersion));
        return true;
    }

    boolean canFinish(HttpServletRequest request, String providerId, String state) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(ATTEMPT) instanceof Attempt attempt)) {
            return false;
        }
        return attempt.providerId().equals(providerId)
                && attempt.state().equals(state)
                && Instant.now().isBefore(attempt.expiresAt())
                && matchesConfiguration(providerId, attempt.version());
    }

    void succeeded(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        Attempt attempt = takeMatchingAttempt(request);
        if (attempt == null || !Instant.now().isBefore(attempt.expiresAt())) {
            redirectExpired(response);
            return;
        }
        try {
            UpstreamIdentity identity = UpstreamProviderConfiguration.identity(authentication);
            if (!attempt.providerId().equals(identity.providerId())
                    || !matchesConfiguration(identity.providerId(), attempt.version())) {
                redirectFailure(response, attempt);
                return;
            }
            if (attempt.localId() == null) {
                finishExternalSignIn(request, response, attempt, identity);
            } else {
                finishBinding(request, response, attempt, identity);
            }
        } catch (UpstreamAccounts.AccountException failure) {
            if (failure.reason() == UpstreamAccounts.Reason.PROVIDER_CHANGED) {
                redirectFailure(response, attempt);
            } else if (attempt.localId() != null) {
                redirectBindingConflict(response);
            } else {
                redirectDisabledAccount(response);
            }
        } catch (IllegalArgumentException failure) {
            redirectFailure(response, attempt);
        }
    }

    void failed(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure) {
        redirectFailure(response, takeMatchingAttempt(request));
    }

    PendingSignup pendingSignup(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || browserAccounts.currentId(request) != null) {
            return null;
        }
        Object candidate = session.getAttribute(SIGNUP);
        if (candidate instanceof PendingSignup pending
                && Instant.now().isBefore(pending.expiresAt())
                && matchesConfiguration(pending.identity().providerId(), pending.version())) {
            return pending;
        }
        session.removeAttribute(SIGNUP);
        return null;
    }

    void cancelSignup(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(SIGNUP);
        }
    }

    void completeLocalLogin(
            HttpServletRequest request,
            HttpServletResponse response,
            BrowserAccountSessions.Account account,
            boolean remember) {
        cancelSignup(request);
        mfa.primarySucceeded(request, response, account, remember);
    }

    private void finishExternalSignIn(
            HttpServletRequest request, HttpServletResponse response, Attempt attempt, UpstreamIdentity identity) {
        if (browserAccounts.currentId(request) != null) {
            redirectFailure(response, attempt);
            return;
        }
        var account = accounts.findLocalAccount(identity);
        if (account.isPresent()) {
            completeLocalLogin(request, response, account.get(), attempt.remember());
            return;
        }
        request.getSession(true)
                .setAttribute(
                        SIGNUP,
                        new PendingSignup(
                                UUID.randomUUID().toString(),
                                identity,
                                attempt.expiresAt(),
                                attempt.remember(),
                                attempt.version()));
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, "/register/external");
    }

    private void finishBinding(
            HttpServletRequest request, HttpServletResponse response, Attempt attempt, UpstreamIdentity identity) {
        if (!attempt.localId().equals(browserAccounts.currentId(request))) {
            redirectFailure(response, attempt);
            return;
        }
        accounts.bind(attempt.localId(), identity, attempt.version(), attempt.accountVersion());
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        if (UpstreamProviderConfiguration.GITHUB.equals(identity.providerId())) {
            response.setHeader(HttpHeaders.LOCATION, "/account/connections?bound=github");
        } else if (UpstreamProviderConfiguration.GOOGLE.equals(identity.providerId())) {
            response.setHeader(HttpHeaders.LOCATION, "/account/connections?bound=google");
        } else {
            response.setHeader(HttpHeaders.LOCATION, "/account/connections?bound=oidc");
        }
    }

    private boolean matchesConfiguration(String providerId, long version) {
        return catalog.matchesVersion(providerId, version);
    }

    private static boolean matchesBinding(BindingIntent binding, String providerId, String localId, Instant now) {
        return binding.providerId().equals(providerId)
                && binding.localId().equals(localId)
                && now.isBefore(binding.expiresAt());
    }

    private static Attempt takeMatchingAttempt(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) {
            return null;
        }
        if (session.getAttribute(ATTEMPT) instanceof Attempt attempt
                && attempt.state().equals(request.getParameter("state"))) {
            session.removeAttribute(ATTEMPT);
            return attempt;
        }
        return null;
    }

    private static <T> T takeAttribute(HttpSession session, String name, Class<T> type) {
        Object value = session.getAttribute(name);
        session.removeAttribute(name);
        return type.isInstance(value) ? type.cast(value) : null;
    }

    private static void redirectExpired(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, "/login?upstream=expired");
    }

    private static void redirectFailure(HttpServletResponse response, Attempt attempt) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        if (attempt != null && attempt.localId() != null) {
            response.setHeader(HttpHeaders.LOCATION, "/account/connections?error=unavailable");
        } else {
            response.setHeader(HttpHeaders.LOCATION, "/login?upstream=error");
        }
    }

    private static void redirectDisabledAccount(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, "/login?upstream=disabled");
    }

    private static void redirectBindingConflict(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, "/account/connections?error=conflict");
    }

    private record BindingIntent(String providerId, String localId, Instant expiresAt, long accountVersion)
            implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    private record Attempt(
            String providerId,
            String state,
            String localId,
            Instant expiresAt,
            boolean remember,
            long version,
            long accountVersion)
            implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    record PendingSignup(
            String confirmationId, UpstreamIdentity identity, Instant expiresAt, boolean remember, long version)
            implements Serializable {
        private static final long serialVersionUID = 1L;
    }
}
