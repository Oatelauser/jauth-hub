package io.github.oatelauser.jauthhub;

import io.github.oatelauser.jauthhub.AccountDirectory.Account;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.stereotype.Component;

@Component
final class BrowserAccountSessions {

    static final String SESSION_DEADLINE = "sessionDeadline";
    static final String PERSIST_COOKIE_FOR = BrowserAccountSessions.class.getName() + ".PERSIST_COOKIE_FOR";
    private static final String ADMIN_ROLE = "ROLE_ADMIN";
    private static final String USER_ROLE = "ROLE_USER";
    private static final String FULL_SIGN_IN = "FACTOR_JAUTH_SIGN_IN";
    private static final String ADMIN_MFA_SKIPPED = "adminMfaSkipped";

    private final AccountDirectory accounts;
    private final BrowserSessionPolicy policy;
    private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();
    private final ChangeSessionIdAuthenticationStrategy fixation = new ChangeSessionIdAuthenticationStrategy();
    private final HttpSessionCsrfTokenRepository csrf = new HttpSessionCsrfTokenRepository();

    BrowserAccountSessions(AccountDirectory accounts, BrowserSessionPolicy policy) {
        this.accounts = accounts;
        this.policy = policy;
    }

    Optional<Account> activeAccount(String id) {
        return accounts.activeAccount(id);
    }

    boolean requiresMfaEnrollment(Account account) {
        return account.admin() && policy.adminMfaRequired();
    }

    String currentId(HttpServletRequest request) {
        var saved = sessions.loadDeferredContext(request).get().getAuthentication();
        if (saved instanceof UsernamePasswordAuthenticationToken local && isCurrent(local, Instant.now())) {
            return local.getName();
        }
        return null;
    }

    boolean isCurrent(UsernamePasswordAuthenticationToken local, Instant now) {
        if (!local.isAuthenticated()
                || !BrowserSessionLifetimeFilter.isLive(local.getDetails(), now)
                || !(local.getDetails() instanceof Map<?, ?> details)) {
            return false;
        }
        if (policy.adminMfaRequired() && details.containsKey(ADMIN_MFA_SKIPPED)) {
            return false;
        }
        boolean admin = local.getAuthorities().stream().anyMatch(role -> ADMIN_ROLE.equals(role.getAuthority()));
        return activeAccount(local.getName())
                .filter(account ->
                        account.admin() == admin && AccountSecurityVersion.matches(details, account.version()))
                .isPresent();
    }

    static long version(Authentication authentication) {
        return AccountSecurityVersion.read(authentication.getDetails());
    }

    void establish(
            HttpServletRequest request,
            HttpServletResponse response,
            Account account,
            boolean remember,
            boolean mfaVerified) {
        var roles = new ArrayList<>(
                account.admin()
                        ? AuthorityUtils.createAuthorityList(USER_ROLE, ADMIN_ROLE)
                        : AuthorityUtils.createAuthorityList(USER_ROLE));
        var now = Instant.now();
        // Spring Security uses the completed factor timestamp for the standard OIDC auth_time claim.
        roles.add(
                FactorGrantedAuthority.withAuthority(FULL_SIGN_IN).issuedAt(now).build());
        var authentication = UsernamePasswordAuthenticationToken.authenticated(account.id(), null, roles);
        var lifetime = policy.absolute(account.admin(), remember);
        var details = new HashMap<>(Map.of(
                BrowserSessionLifetimeFilter.AUTH_TIME,
                now.toString(),
                SESSION_DEADLINE,
                now.plus(lifetime).toString(),
                AccountSecurityVersion.KEY,
                Long.toString(account.version())));
        // Mark skipped MFA so restoring the requirement also invalidates these persisted sessions.
        if (account.admin() && !mfaVerified) {
            details.put(ADMIN_MFA_SKIPPED, "true");
        }
        authentication.setDetails(details);
        if (remember && !account.admin()) {
            request.setAttribute(PERSIST_COOKIE_FOR, Math.toIntExact(lifetime.toSeconds()));
        }
        fixation.onAuthentication(authentication, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        sessions.saveContext(context, request, response);
        var session = request.getSession(false);
        if (session != null) {
            session.setMaxInactiveInterval(policy.idleSeconds(account.admin(), remember));
        }
        csrf.saveToken(null, request, response);
    }

    void clear(HttpServletRequest request, HttpServletResponse response) {
        SecurityContextHolder.clearContext();
        sessions.saveContext(SecurityContextHolder.createEmptyContext(), request, response);
    }
}
