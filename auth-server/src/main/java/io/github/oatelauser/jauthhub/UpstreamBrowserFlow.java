package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.stereotype.Component;

@Component
final class UpstreamBrowserFlow {

    private static final String PREFIX = UpstreamBrowserFlow.class.getName() + ".";
    private static final String BINDING = PREFIX + "BINDING";
    private static final String ATTEMPT = PREFIX + "ATTEMPT";
    private static final String SIGNUP = PREFIX + "SIGNUP";
    private static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final Duration BINDING_PROOF_LIFETIME = Duration.ofMinutes(5);

    private final HttpSessionSecurityContextRepository localSessions = new HttpSessionSecurityContextRepository();
    private final HttpSessionCsrfTokenRepository csrf = new HttpSessionCsrfTokenRepository();
    private final ChangeSessionIdAuthenticationStrategy sessionFixation = new ChangeSessionIdAuthenticationStrategy();
    private final UpstreamCatalog catalog;
    private final UpstreamAccounts accounts;

    UpstreamBrowserFlow(UpstreamCatalog catalog, UpstreamAccounts accounts) {
        this.catalog = catalog;
        this.accounts = accounts;
    }

    void authorizeBinding(HttpServletRequest request, String providerId, String localId) {
        request.getSession(true)
                .setAttribute(
                        BINDING,
                        new BindingIntent(providerId, localId, Instant.now().plus(BINDING_PROOF_LIFETIME)));
    }

    boolean begin(HttpServletRequest request, String providerId, String state) {
        if (state == null || !catalog.enabled(providerId)) {
            return false;
        }
        var session = request.getSession(true);
        var currentId = localId(request);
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
        session.setAttribute(ATTEMPT, new Attempt(providerId, state, currentId, expires));
        return true;
    }

    boolean canFinish(HttpServletRequest request, String providerId, String state) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(ATTEMPT) instanceof Attempt attempt)) {
            return false;
        }
        return attempt.providerId().equals(providerId)
                && attempt.state().equals(state)
                && Instant.now().isBefore(attempt.expiresAt());
    }

    void succeeded(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        Attempt attempt = takeMatchingAttempt(request);
        if (attempt == null || !Instant.now().isBefore(attempt.expiresAt())) {
            redirectExpired(response);
            return;
        }
        try {
            UpstreamIdentity identity = UpstreamProviderConfiguration.identity(authentication);
            if (!attempt.providerId().equals(identity.providerId()) || !catalog.enabled(identity.providerId())) {
                redirectFailure(response, attempt);
                return;
            }
            if (attempt.localId() == null) {
                finishExternalSignIn(request, response, attempt, identity);
            } else {
                finishBinding(request, response, attempt, identity);
            }
        } catch (UpstreamAccounts.AccountException failure) {
            if (attempt.localId() != null) {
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
        if (session == null || localId(request) != null) {
            return null;
        }
        Object candidate = session.getAttribute(SIGNUP);
        if (candidate instanceof PendingSignup pending
                && Instant.now().isBefore(pending.expiresAt())
                && catalog.enabled(pending.identity().providerId())) {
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

    void completeLocalLogin(HttpServletRequest request, HttpServletResponse response, String accountId) {
        cancelSignup(request);
        // A successful provider proof is mapped into the same local session and lifetime as a password login.
        var local = UsernamePasswordAuthenticationToken.authenticated(
                accountId, null, AuthorityUtils.createAuthorityList("ROLE_USER"));
        var details = HashMap.<String, String>newHashMap(1);
        details.put(BrowserSessionLifetimeFilter.AUTH_TIME, Instant.now().toString());
        local.setDetails(details);
        sessionFixation.onAuthentication(local, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(local);
        SecurityContextHolder.setContext(context);
        localSessions.saveContext(context, request, response);
        csrf.saveToken(null, request, response);
        BrowserAuthorizationJourney.finishLogin(request, response);
    }

    private void finishExternalSignIn(
            HttpServletRequest request, HttpServletResponse response, Attempt attempt, UpstreamIdentity identity) {
        if (localId(request) != null) {
            redirectFailure(response, attempt);
            return;
        }
        var account = accounts.findLocalAccountId(identity);
        if (account.isPresent()) {
            completeLocalLogin(request, response, account.get());
            return;
        }
        request.getSession(true)
                .setAttribute(SIGNUP, new PendingSignup(UUID.randomUUID().toString(), identity, attempt.expiresAt()));
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, "/register/external");
    }

    private void finishBinding(
            HttpServletRequest request, HttpServletResponse response, Attempt attempt, UpstreamIdentity identity) {
        if (!attempt.localId().equals(localId(request))) {
            redirectFailure(response, attempt);
            return;
        }
        accounts.bind(attempt.localId(), identity);
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        if (UpstreamProviderConfiguration.GITHUB.equals(identity.providerId())) {
            response.setHeader(HttpHeaders.LOCATION, "/account/connections?bound=github");
        } else {
            response.setHeader(HttpHeaders.LOCATION, "/account/connections?bound=google");
        }
    }

    private String localId(HttpServletRequest request) {
        var authentication = localSessions.loadDeferredContext(request).get().getAuthentication();
        if (authentication instanceof UsernamePasswordAuthenticationToken local
                && local.isAuthenticated()
                && BrowserSessionLifetimeFilter.isLive(local.getDetails(), Instant.now())) {
            return local.getName();
        }
        return null;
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

    private record BindingIntent(String providerId, String localId, Instant expiresAt) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    private record Attempt(String providerId, String state, String localId, Instant expiresAt) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    record PendingSignup(String confirmationId, UpstreamIdentity identity, Instant expiresAt) implements Serializable {
        private static final long serialVersionUID = 1L;
    }
}
