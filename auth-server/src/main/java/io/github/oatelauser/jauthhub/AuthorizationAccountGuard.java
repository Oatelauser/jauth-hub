package io.github.oatelauser.jauthhub;

import java.security.Principal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class AuthorizationAccountGuard {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    AuthorizationAccountGuard(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactions);
    }

    /** Revocation and grant writes take the account row before any grant row. */
    boolean lockCurrent(Authentication authentication) {
        if (!(authentication instanceof UsernamePasswordAuthenticationToken local) || !local.isAuthenticated()) {
            return false;
        }
        return jdbc
                .queryForList(
                        "select security_version from jauth_local_account where id = ? and enabled = true for update",
                        Long.class,
                        local.getName())
                .stream()
                .anyMatch(version -> BrowserAccountSessions.matchesVersion(local.getDetails(), version));
    }

    boolean lockSavedGrant(OAuth2Authorization authorization) {
        Object saved = authorization.getAttribute(Principal.class.getName());
        return saved instanceof Authentication authentication && lockCurrent(authentication);
    }

    static boolean matchesGrantVersion(OAuth2Authorization authorization, long version) {
        Object saved = authorization.getAttribute(Principal.class.getName());
        return saved instanceof Authentication authentication
                && BrowserAccountSessions.matchesVersion(authentication.getDetails(), version);
    }

    AuthenticationProvider protectAuthorizationRequest(AuthenticationProvider delegate) {
        return new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication request) {
                if (!(request.getPrincipal() instanceof UsernamePasswordAuthenticationToken local)) {
                    return delegate.authenticate(request);
                }
                return transactions.execute(status -> {
                    if (!lockCurrent(local)) {
                        throw new OAuth2AuthorizationCodeRequestAuthenticationException(
                                new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST), null);
                    }
                    return delegate.authenticate(request);
                });
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return delegate.supports(authentication);
            }
        };
    }
}
