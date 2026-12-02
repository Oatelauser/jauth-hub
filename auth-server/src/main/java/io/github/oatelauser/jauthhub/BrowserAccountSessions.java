package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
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
    private static final String SECURITY_VERSION = "securityVersion";
    private static final String ADMIN_ROLE = "ROLE_ADMIN";
    private static final String USER_ROLE = "ROLE_USER";
    private static final String FULL_SIGN_IN = "FACTOR_JAUTH_SIGN_IN";

    private final JdbcTemplate jdbc;
    private final BrowserSessionPolicy policy;
    private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();
    private final ChangeSessionIdAuthenticationStrategy fixation = new ChangeSessionIdAuthenticationStrategy();
    private final HttpSessionCsrfTokenRepository csrf = new HttpSessionCsrfTokenRepository();

    BrowserAccountSessions(JdbcTemplate jdbc, BrowserSessionPolicy policy) {
        this.jdbc = jdbc;
        this.policy = policy;
    }

    Optional<Account> activeAccount(String id) {
        return jdbc
                .query(
                        """
                        select username, is_admin, security_version from jauth_local_account
                        where id = ? and enabled = true
                        """,
                        (row, index) -> new Account(
                                id,
                                row.getString("username"),
                                row.getBoolean("is_admin"),
                                row.getLong("security_version")),
                        id)
                .stream()
                .findFirst();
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
        boolean admin = local.getAuthorities().stream().anyMatch(role -> ADMIN_ROLE.equals(role.getAuthority()));
        return activeAccount(local.getName())
                .filter(account -> account.admin() == admin && matchesVersion(details, account.version()))
                .isPresent();
    }

    static boolean matchesVersion(Object details, long version) {
        return details instanceof Map<?, ?> values && Long.toString(version).equals(values.get(SECURITY_VERSION));
    }

    static long version(Authentication authentication) {
        if (authentication.getDetails() instanceof Map<?, ?> details
                && details.get(SECURITY_VERSION) instanceof String value) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ex) {
                return -1;
            }
        }
        return -1;
    }

    void establish(HttpServletRequest request, HttpServletResponse response, Account account, boolean remember) {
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
        authentication.setDetails(new HashMap<>(Map.of(
                BrowserSessionLifetimeFilter.AUTH_TIME,
                now.toString(),
                SESSION_DEADLINE,
                now.plus(lifetime).toString(),
                SECURITY_VERSION,
                Long.toString(account.version()))));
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

    record Account(String id, String username, boolean admin, long version) {}
}
