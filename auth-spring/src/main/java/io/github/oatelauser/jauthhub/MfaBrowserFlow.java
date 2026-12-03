package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
final class MfaBrowserFlow {

    private static final String INTERACTION = MfaBrowserFlow.class.getName() + ".INTERACTION";
    private static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final Duration SETTINGS_LIFETIME = Duration.ofMinutes(5);

    private final BrowserAccountSessions accounts;
    private final MfaCredentials credentials;

    MfaBrowserFlow(BrowserAccountSessions accounts, MfaCredentials credentials) {
        this.accounts = accounts;
        this.credentials = credentials;
    }

    void passwordSucceeded(
            HttpServletRequest request, HttpServletResponse response, Authentication authentication, boolean remember) {
        // A password verified before a revocation cannot start MFA or a session at the new account version.
        AccountDirectory.Account account = null;
        if (authentication.getPrincipal() instanceof LocalAccountServiceImpl.Credential credential) {
            account = accounts.activeAccount(credential.getUsername())
                    .filter(current -> current.version() == credential.version())
                    .orElse(null);
        }
        primarySucceeded(request, response, account, remember);
    }

    void primarySucceeded(
            HttpServletRequest request,
            HttpServletResponse response,
            AccountDirectory.Account account,
            boolean remember) {
        accounts.clear(request, response);
        discard(request);
        if (account == null
                || accounts.activeAccount(account.id()).filter(account::equals).isEmpty()) {
            BrowserAuthorizationJourney.redirect(response, BrowserAuthorizationJourney.Page.ERROR);
            return;
        }
        if (credentials.enrolled(account.id())) {
            begin(request, account, Stage.CHALLENGE, remember, LIFETIME);
            redirect(response, Page.CHALLENGE);
            return;
        }
        if (accounts.requiresMfaEnrollment(account)) {
            begin(request, account, Stage.REQUIRED_SETUP, false, LIFETIME);
            redirect(response, Page.SETUP);
            return;
        }
        finishLogin(request, response, account, remember, false);
    }

    boolean startSettings(HttpServletRequest request, Authentication authentication) {
        return accounts.activeAccount(authentication.getName())
                .filter(account -> AccountSecurityVersion.matches(authentication.getDetails(), account.version()))
                .filter(account -> !credentials.enrolled(account.id()))
                .map(account -> {
                    begin(request, account, Stage.SETTINGS_SETUP, false, SETTINGS_LIFETIME);
                    return true;
                })
                .orElse(false);
    }

    Optional<Interaction> current(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(INTERACTION) instanceof Interaction flow)) {
            return Optional.empty();
        }
        if (Instant.now().isBefore(flow.expiresAt())
                && currentAccount(request, flow).isPresent()) {
            return Optional.of(flow);
        }
        session.removeAttribute(INTERACTION);
        return Optional.empty();
    }

    Optional<Interaction> current(HttpServletRequest request, String interactionId) {
        return current(request).filter(flow -> flow.id().equals(interactionId));
    }

    SetupView prepareEnrollment(HttpServletRequest request, Interaction flow) {
        var account = currentAccount(request, flow).orElseThrow(ExpiredException::new);
        var enrollment = credentials.newEnrollment(account.id(), account.username());
        var setup = new Enrollment(UUID.randomUUID().toString(), enrollment.enrollmentKey());
        store(request, flow.withEnrollment(setup));
        return new SetupView(setup.id(), enrollment.secret(), enrollment.uri());
    }

    List<String> enroll(HttpServletRequest request, Interaction flow, String setupId, String code) {
        var setup = flow.enrollment();
        if (setup == null || !setup.id().equals(setupId)) {
            throw new ExpiredException();
        }
        var recovery = credentials.enroll(flow.accountId(), flow.securityVersion(), setup.sealedKey(), code);
        if (!recovery.isEmpty()) {
            store(request, flow.awaitingAcknowledgement());
        }
        return recovery;
    }

    void verify(HttpServletRequest request, HttpServletResponse response, String id, String code, boolean recovery) {
        var flow = current(request, id)
                .filter(candidate -> candidate.stage() == Stage.CHALLENGE)
                .orElse(null);
        if (flow == null) {
            redirect(response, Page.EXPIRED);
        } else if (credentials.verify(flow.accountId(), flow.securityVersion(), code, recovery)) {
            complete(request, response, flow);
        } else {
            redirect(response, recovery ? Page.BAD_RECOVERY_CODE : Page.BAD_CODE);
        }
    }

    void acknowledge(HttpServletRequest request, HttpServletResponse response, String id) {
        var flow = current(request, id)
                .filter(candidate -> candidate.stage() == Stage.RECOVERY_CODES)
                .orElse(null);
        if (flow != null && credentials.enrolled(flow.accountId())) {
            complete(request, response, flow);
        } else {
            redirect(response, Page.EXPIRED);
        }
    }

    void cancel(HttpServletRequest request, HttpServletResponse response, String id) {
        var flow = current(request, id).orElse(null);
        if (flow == null) {
            redirect(response, Page.EXPIRED);
            return;
        }
        discard(request);
        redirect(response, flow.settings() ? Page.ACCOUNT : Page.LOGIN);
    }

    private void complete(HttpServletRequest request, HttpServletResponse response, Interaction flow) {
        var account = currentAccount(request, flow).orElse(null);
        discard(request);
        if (account == null) {
            redirect(response, Page.EXPIRED);
        } else if (flow.settings()) {
            redirect(response, Page.ACCOUNT);
        } else {
            finishLogin(request, response, account, flow.remember(), true);
        }
    }

    private Optional<AccountDirectory.Account> currentAccount(HttpServletRequest request, Interaction flow) {
        String signedInId = accounts.currentId(request);
        if (flow.settings() ? !flow.accountId().equals(signedInId) : signedInId != null) {
            return Optional.empty();
        }
        return accounts.activeAccount(flow.accountId())
                .filter(account -> account.version() == flow.securityVersion() && account.admin() == flow.admin());
    }

    private void finishLogin(
            HttpServletRequest request,
            HttpServletResponse response,
            AccountDirectory.Account account,
            boolean remember,
            boolean mfaVerified) {
        accounts.establish(request, response, account, remember, mfaVerified);
        BrowserAuthorizationJourney.finishLogin(request, response);
    }

    private static void begin(
            HttpServletRequest request,
            AccountDirectory.Account account,
            Stage stage,
            boolean remember,
            Duration lifetime) {
        store(
                request,
                new Interaction(
                        UUID.randomUUID().toString(),
                        account.id(),
                        account.version(),
                        account.admin(),
                        stage,
                        Instant.now().plus(lifetime),
                        stage == Stage.SETTINGS_SETUP,
                        remember,
                        null));
    }

    private static void store(HttpServletRequest request, Interaction flow) {
        request.getSession(true).setAttribute(INTERACTION, flow);
    }

    private static void discard(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(INTERACTION);
        }
    }

    static void redirect(HttpServletResponse response, Page page) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        switch (page) {
            case CHALLENGE -> response.setHeader(HttpHeaders.LOCATION, "/auth/mfa");
            case SETUP -> response.setHeader(HttpHeaders.LOCATION, "/auth/mfa/setup");
            case ACCOUNT -> response.setHeader(HttpHeaders.LOCATION, "/account/connections");
            case LOGIN -> response.setHeader(HttpHeaders.LOCATION, "/login");
            case EXPIRED -> response.setHeader(HttpHeaders.LOCATION, "/auth/mfa?error=expired");
            case BAD_CODE -> response.setHeader(HttpHeaders.LOCATION, "/auth/mfa?error=bad_code");
            case BAD_RECOVERY_CODE ->
                response.setHeader(HttpHeaders.LOCATION, "/auth/mfa?error=bad_code&method=recovery");
            case RATE_LIMITED -> response.setHeader(HttpHeaders.LOCATION, "/auth/mfa?error=rate_limited");
            case RECOVERY_RATE_LIMITED ->
                response.setHeader(HttpHeaders.LOCATION, "/auth/mfa?error=rate_limited&method=recovery");
            case UNAVAILABLE -> response.setHeader(HttpHeaders.LOCATION, "/auth/mfa?error=unavailable");
            default -> throw new IllegalStateException("Unknown MFA page");
        }
    }

    enum Page {
        /** Returning user must prove an enrolled factor. */
        CHALLENGE,
        /** Display enrollment for the live request. */
        SETUP,
        /** Return to security settings after optional enrollment. */
        ACCOUNT,
        /** Return to the first step of authentication. */
        LOGIN,
        /** Primary proof is no longer usable. */
        EXPIRED,
        /** Retry with a fresh code. */
        BAD_CODE,
        /** Keep the recovery code input visible after an unsuccessful attempt. */
        BAD_RECOVERY_CODE,
        /** Attempts for this account reached the fixed-window budget. */
        RATE_LIMITED,
        /** Keep the recovery code input visible when its attempt budget is exhausted. */
        RECOVERY_RATE_LIMITED,
        /** Credential protection or verification is temporarily unavailable. */
        UNAVAILABLE
    }

    enum Stage {
        /** Primary proof is valid; factor proof is still required. */
        CHALLENGE("challenge"),
        /** An administrator must set up TOTP before acquiring a session. */
        REQUIRED_SETUP("required-setup"),
        /** An existing session is setting up an optional factor. */
        SETTINGS_SETUP("setup"),
        /** Codes have been issued once and require acknowledgement. */
        RECOVERY_CODES("recovery-codes");

        private final String wire;

        Stage(String wire) {
            this.wire = wire;
        }

        String wire() {
            return wire;
        }

        boolean acceptsEnrollment() {
            return this == REQUIRED_SETUP || this == SETTINGS_SETUP;
        }
    }

    record Interaction(
            String id,
            String accountId,
            long securityVersion,
            boolean admin,
            Stage stage,
            Instant expiresAt,
            boolean settings,
            boolean remember,
            Enrollment enrollment)
            implements Serializable {
        private static final long serialVersionUID = 1L;

        Interaction withEnrollment(Enrollment next) {
            return new Interaction(id, accountId, securityVersion, admin, stage, expiresAt, settings, remember, next);
        }

        Interaction awaitingAcknowledgement() {
            return new Interaction(
                    id, accountId, securityVersion, admin, Stage.RECOVERY_CODES, expiresAt, settings, remember, null);
        }
    }

    private record Enrollment(String id, String sealedKey) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    record SetupView(String setupId, String secret, String uri) {}

    static final class ExpiredException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
