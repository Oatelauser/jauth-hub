package io.github.oatelauser.jauthhub;

import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

final class BrowserConsentProvider implements AuthenticationProvider {

    static final OAuth2TokenType STATE_TOKEN = new OAuth2TokenType(OAuth2ParameterNames.STATE);

    private final AuthenticationProvider delegate;
    private final OAuth2AuthorizationService authorizations;
    private final RegisteredClientRepository clients;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AuthorizationAccountGuard accountGuard;
    private final SecurityAudit audit;

    BrowserConsentProvider(
            AuthenticationProvider delegate,
            OAuth2AuthorizationService authorizations,
            RegisteredClientRepository clients,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            AuthorizationAccountGuard accountGuard,
            SecurityAudit audit) {
        this.delegate = delegate;
        this.authorizations = authorizations;
        this.clients = clients;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.accountGuard = accountGuard;
        this.audit = audit;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        OAuth2AuthorizationConsentAuthenticationToken consent =
                (OAuth2AuthorizationConsentAuthenticationToken) authentication;
        Decision outcome = transactions.execute(status -> recordDecision(consent));
        if (outcome == null) {
            throw protocolError(OAuth2ErrorCodes.SERVER_ERROR, null);
        }
        if (outcome.failure() != null) {
            throw outcome.failure();
        }
        return outcome.success();
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2AuthorizationConsentAuthenticationToken.class.equals(authentication);
    }

    private Decision recordDecision(OAuth2AuthorizationConsentAuthenticationToken consent) {
        Authentication principal = (Authentication) consent.getPrincipal();
        if (!accountGuard.lockCurrent(principal) || !accountGuard.lockClient(consent.getClientId())) {
            throw protocolError(OAuth2ErrorCodes.INVALID_REQUEST, null);
        }
        // Serialize updates to a pending grant before Spring re-reads the state and consumes it.
        List<String> locked = jdbc.queryForList(
                "select id from oauth2_authorization where state = ? for update", String.class, consent.getState());
        OAuth2Authorization pending = authorizations.findByToken(consent.getState(), STATE_TOKEN);
        RegisteredClient client = clients.findByClientId(consent.getClientId());
        if (locked.size() != 1
                || pending == null
                || !locked.getFirst().equals(pending.getId())
                || !pending.getPrincipalName().equals(principal.getName())
                || client == null
                || !pending.getRegisteredClientId().equals(client.getId())) {
            throw protocolError(OAuth2ErrorCodes.INVALID_REQUEST, null);
        }
        OAuth2AuthorizationRequest original = pending.getAttribute(OAuth2AuthorizationRequest.class.getName());
        if (original == null
                || !StringUtils.hasText(original.getRedirectUri())
                || !client.getRedirectUris().contains(original.getRedirectUri())) {
            throw protocolError(OAuth2ErrorCodes.INVALID_REQUEST, null);
        }
        if (consent.getScopes().isEmpty()) {
            authorizations.remove(pending);
            return new Decision(null, protocolError(OAuth2ErrorCodes.ACCESS_DENIED, errorTarget(original, principal)));
        }
        Set<String> approved = consent.getScopes();
        boolean omittedRequiredOpenId =
                original.getScopes().contains(OidcScopes.OPENID) && !approved.contains(OidcScopes.OPENID);
        if (!original.getScopes().containsAll(approved) || omittedRequiredOpenId) {
            throw protocolError(OAuth2ErrorCodes.INVALID_SCOPE, errorTarget(original, principal));
        }
        OAuth2AuthorizationCodeRequestAuthenticationToken result =
                (OAuth2AuthorizationCodeRequestAuthenticationToken) delegate.authenticate(consent);
        var issued = limitIssuedScopes(pending, principal, result, approved);
        audit.record("app.authorized", principal.getName(), principal.getName(), client.getId(), null);
        return new Decision(issued, null);
    }

    private Authentication limitIssuedScopes(
            OAuth2Authorization pending,
            Authentication principal,
            OAuth2AuthorizationCodeRequestAuthenticationToken result,
            Set<String> approved) {
        if (result == null) {
            throw protocolError(OAuth2ErrorCodes.SERVER_ERROR, null);
        }
        if (approved.equals(result.getScopes())) {
            return result;
        }
        // Spring may include scopes from prior consent. Retain historical consent and narrow this grant.
        OAuth2Authorization issued = authorizations.findById(pending.getId());
        if (issued == null) {
            throw protocolError(OAuth2ErrorCodes.SERVER_ERROR, null);
        }
        authorizations.save(
                OAuth2Authorization.from(issued).authorizedScopes(approved).build());
        return new OAuth2AuthorizationCodeRequestAuthenticationToken(
                result.getAuthorizationUri(),
                result.getClientId(),
                principal,
                result.getAuthorizationCode(),
                result.getRedirectUri(),
                result.getState(),
                approved);
    }

    private static OAuth2AuthorizationCodeRequestAuthenticationToken errorTarget(
            OAuth2AuthorizationRequest original, Authentication principal) {
        return new OAuth2AuthorizationCodeRequestAuthenticationToken(
                original.getAuthorizationUri(),
                original.getClientId(),
                principal,
                original.getRedirectUri(),
                original.getState(),
                original.getScopes(),
                original.getAdditionalParameters());
    }

    private static OAuth2AuthorizationCodeRequestAuthenticationException protocolError(
            String code, OAuth2AuthorizationCodeRequestAuthenticationToken target) {
        return new OAuth2AuthorizationCodeRequestAuthenticationException(new OAuth2Error(code), target);
    }

    private record Decision(Authentication success, OAuth2AuthorizationCodeRequestAuthenticationException failure) {}
}
