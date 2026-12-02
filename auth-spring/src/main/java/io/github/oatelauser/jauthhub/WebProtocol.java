package io.github.oatelauser.jauthhub;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenIntrospection;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.TransactionTemplate;

final class WebProtocol {

    private final TransactionTemplate transaction;
    private final OAuth2AuthorizationService authorizations;
    private final TokenFamilies families;
    private final AuthorizationAccountGuard accountGuard;
    private final AccountGrants grants;
    private final GrantCatalogPolicy catalog;
    private final SecurityAudit audit;
    private final ProtocolRequestQuota quotas;

    WebProtocol(
            TransactionTemplate transaction,
            OAuth2AuthorizationService authorizations,
            TokenFamilies families,
            AuthorizationAccountGuard accountGuard,
            AccountGrants grants,
            GrantCatalogPolicy catalog,
            SecurityAudit audit,
            ProtocolRequestQuota quotas) {
        this.transaction = transaction;
        this.authorizations = authorizations;
        this.families = families;
        this.accountGuard = accountGuard;
        this.grants = grants;
        this.catalog = catalog;
        this.audit = audit;
        this.quotas = quotas;
    }

    void configure(OAuth2AuthorizationServerConfigurer server) {
        server.clientAuthentication(endpoint ->
                endpoint.authenticationProviders(providers -> providers.forEach(provider -> {
                    if (provider instanceof ClientSecretAuthenticationProvider clientSecrets) {
                        clientSecrets.setPasswordEncoder(new ManagedClientPasswords());
                    }
                })));
        server.authorizationServerMetadataEndpoint(endpoint -> endpoint.authorizationServerMetadataCustomizer(
                metadata -> metadata.claims(WebProtocol::describeCapabilities)
                        .claim("scopes_supported", catalog.advertisedScopes())));
        server.oidc(oidc -> oidc.providerConfigurationEndpoint(endpoint ->
                endpoint.providerConfigurationCustomizer(metadata -> metadata.claims(WebProtocol::describeCapabilities)
                        .claim("scopes_supported", catalog.advertisedScopes()))));
        server.tokenEndpoint(endpoint -> endpoint.errorResponseHandler(quotas::onFailure)
                .authenticationProviders(providers -> providers.replaceAll(this::wrapExchange)));
        server.tokenRevocationEndpoint(endpoint -> endpoint.authenticationProviders(providers ->
                        providers.replaceAll(provider -> provider instanceof OAuth2TokenRevocationAuthenticationProvider
                                ? new Revocation(provider)
                                : provider))
                .errorResponseHandler(quotas::onFailure));
        server.tokenIntrospectionEndpoint(endpoint -> endpoint.authenticationProviders(
                        providers -> providers.replaceAll(
                                provider -> provider instanceof OAuth2TokenIntrospectionAuthenticationProvider
                                        ? new ResourceIntrospection(provider)
                                        : provider))
                .errorResponseHandler(quotas::onFailure));
    }

    private static void describeCapabilities(Map<String, Object> claims) {
        claims.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        claims.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "none"));
        for (String endpoint : List.of("introspection", "revocation")) {
            claims.put(endpoint + "_endpoint_auth_methods_supported", List.of("client_secret_basic"));
        }
        claims.remove("tls_client_certificate_bound_access_tokens");
        claims.remove("dpop_signing_alg_values_supported");
    }

    private AuthenticationProvider wrapExchange(AuthenticationProvider provider) {
        if (provider instanceof OAuth2AuthorizationCodeAuthenticationProvider) {
            return new CodeExchange(provider);
        }
        if (provider instanceof OAuth2RefreshTokenAuthenticationProvider) {
            return new RefreshExchange(provider);
        }
        return provider;
    }

    private Authentication inGrantTransaction(Supplier<Authentication> operation) {
        var result = transaction.execute(status -> {
            try {
                return new ExchangeResult(operation.get(), null);
            } catch (OAuth2AuthenticationException exception) {
                // Protocol failures can intentionally revoke credentials. Throw only after the transaction commits.
                return new ExchangeResult(null, exception);
            }
        });
        if (result == null) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.SERVER_ERROR);
        }
        if (result.failure() != null) {
            throw result.failure();
        }
        return result.authentication();
    }

    private static OAuth2ClientAuthenticationToken authenticatedClient(Authentication request) {
        if (request.getPrincipal() instanceof OAuth2ClientAuthenticationToken client && client.isAuthenticated()) {
            return client;
        }
        throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
    }

    private static RegisteredClient clientRegistration(OAuth2ClientAuthenticationToken client) {
        var registration = client.getRegisteredClient();
        if (registration == null) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
        }
        return registration;
    }

    private static OAuth2AccessTokenAuthenticationToken accessTokenResult(Authentication result) {
        if (result instanceof OAuth2AccessTokenAuthenticationToken tokens) {
            return tokens;
        }
        throw new IllegalStateException("Token provider did not issue tokens");
    }

    private static OAuth2AuthenticationException invalidGrant() {
        return new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
    }

    private final class CodeExchange implements AuthenticationProvider {
        private final AuthenticationProvider provider;

        private CodeExchange(AuthenticationProvider provider) {
            this.provider = provider;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            var exchange = (OAuth2AuthorizationCodeAuthenticationToken) authentication;
            var registration = clientRegistration(authenticatedClient(exchange));
            quotas.require(ProtocolRequestQuota.Endpoint.TOKEN, registration.getId());
            return inGrantTransaction(() -> exchangeLocked(exchange, registration));
        }

        private Authentication exchangeLocked(
                OAuth2AuthorizationCodeAuthenticationToken exchange, RegisteredClient registration) {
            var pending = authorizations.findByToken(exchange.getCode(), DigestAuthorizationServiceImpl.CODE);
            if (pending == null
                    || !registration.getId().equals(pending.getRegisteredClientId())
                    || !accountGuard.lockSavedGrant(pending)
                    || !catalog.lockAuthenticatedClient(registration)) {
                throw invalidGrant();
            }
            var current = authorizations.findByToken(exchange.getCode(), DigestAuthorizationServiceImpl.CODE);
            if (current == null || !pending.getId().equals(current.getId())) {
                throw invalidGrant();
            }
            try {
                var result = accessTokenResult(provider.authenticate(exchange));
                var refresh = result.getRefreshToken();
                if (refresh != null) {
                    var issuedAt = refresh.getIssuedAt();
                    if (issuedAt == null) {
                        throw new IllegalStateException("Refresh token has no issuance time");
                    }
                    families.start(current.getId(), issuedAt);
                }
                return result;
            } catch (OAuth2AuthenticationException exception) {
                propagateCodeReplay(current);
                throw exception;
            }
        }

        private void propagateCodeReplay(OAuth2Authorization current) {
            var refresh = current.getRefreshToken();
            if (refresh == null || refresh.isInvalidated()) {
                return;
            }
            var updated = authorizations.findById(current.getId());
            var updatedRefresh = updated == null ? null : updated.getRefreshToken();
            if (updatedRefresh != null && updatedRefresh.isInvalidated()) {
                families.revoke(current.getId(), Instant.now());
            }
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return provider.supports(authentication);
        }
    }

    private final class RefreshExchange implements AuthenticationProvider {
        private final AuthenticationProvider provider;

        private RefreshExchange(AuthenticationProvider provider) {
            this.provider = provider;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            var refresh = (OAuth2RefreshTokenAuthenticationToken) authentication;
            var client = authenticatedClient(refresh);
            if (!ClientAuthenticationMethod.CLIENT_SECRET_BASIC.equals(client.getClientAuthenticationMethod())) {
                throw invalidGrant();
            }
            var registration = clientRegistration(client);
            quotas.require(ProtocolRequestQuota.Endpoint.TOKEN, registration.getId());
            return inGrantTransaction(() -> exchangeLocked(refresh, registration));
        }

        private Authentication exchangeLocked(
                OAuth2RefreshTokenAuthenticationToken refresh, RegisteredClient registration) {
            String digest = DigestAuthorizationServiceImpl.digest(refresh.getRefreshToken());
            var reference = families.locateRefresh(digest)
                    .filter(entry -> registration.getId().equals(entry.clientId()))
                    .orElseThrow(WebProtocol::invalidGrant);
            if (!families.lockAccount(reference.accountId()) || !catalog.lockAuthenticatedClient(registration)) {
                throw invalidGrant();
            }
            var current = families.locateRefresh(digest)
                    .filter(entry -> reference.authorizationId().equals(entry.authorizationId())
                            && registration.getId().equals(entry.clientId()))
                    .orElseThrow(WebProtocol::invalidGrant);
            Instant now = Instant.now();
            if (current.spent()) {
                families.revoke(current.authorizationId(), now);
                throw invalidGrant();
            }
            if (families.deadline(current.authorizationId())
                    .filter(now::isBefore)
                    .isEmpty()) {
                throw invalidGrant();
            }
            var previous = authorizations.findByToken(refresh.getRefreshToken(), OAuth2TokenType.REFRESH_TOKEN);
            if (previous == null) {
                throw invalidGrant();
            }
            var result = accessTokenResult(provider.authenticate(refresh));
            var rotated = result.getRefreshToken();
            if (rotated == null || rotated.getTokenValue().equals(refresh.getRefreshToken())) {
                throw new IllegalStateException("Refresh token rotation did not replace the consumed value");
            }
            families.consume(current.authorizationId(), digest);
            families.retainPreviousAccess(previous, registration, authorizations);
            families.clearExpiredAccess(current.authorizationId(), now);
            audit.record("token.refreshed", null, current.accountId(), registration.getId(), null);
            return result;
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return provider.supports(authentication);
        }
    }

    private final class Revocation implements AuthenticationProvider {
        private final AuthenticationProvider provider;

        private Revocation(AuthenticationProvider provider) {
            this.provider = provider;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            var revocation = (OAuth2TokenRevocationAuthenticationToken) authentication;
            var registration = clientRegistration(authenticatedClient(revocation));
            quotas.require(ProtocolRequestQuota.Endpoint.REVOCATION, registration.getId());
            return inGrantTransaction(() -> revokeLocked(revocation, registration));
        }

        private Authentication revokeLocked(
                OAuth2TokenRevocationAuthenticationToken revocation, RegisteredClient registration) {
            String clientId = registration.getId();
            String digest = DigestAuthorizationServiceImpl.digest(revocation.getToken());
            var refresh = families.locateRefresh(digest).orElse(null);
            if (refresh != null) {
                return revokeFamily(revocation, registration, digest, refresh);
            }
            var owner = authorizations.findByToken(revocation.getToken(), null);
            if (owner == null
                    || !clientId.equals(owner.getRegisteredClientId())
                    || !families.lockAccount(owner.getPrincipalName())
                    || !catalog.lockAuthenticatedClient(registration)) {
                return revocation;
            }
            return provider.authenticate(revocation);
        }

        private Authentication revokeFamily(
                OAuth2TokenRevocationAuthenticationToken revocation,
                RegisteredClient registration,
                String digest,
                TokenFamilies.RefreshReference previous) {
            String clientId = registration.getId();
            if (!clientId.equals(previous.clientId())
                    || !families.lockAccount(previous.accountId())
                    || !catalog.lockAuthenticatedClient(registration)) {
                return revocation;
            }
            families.locateRefresh(digest)
                    .filter(current -> previous.authorizationId().equals(current.authorizationId())
                            && clientId.equals(current.clientId()))
                    .ifPresent(current -> families.revoke(current.authorizationId(), Instant.now()));
            return revocation;
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return provider.supports(authentication);
        }
    }

    private final class ResourceIntrospection implements AuthenticationProvider {
        private final AuthenticationProvider provider;

        private ResourceIntrospection(AuthenticationProvider provider) {
            this.provider = provider;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            var request = (OAuth2TokenIntrospectionAuthenticationToken) authentication;
            if (!(request.getPrincipal() instanceof OAuth2ClientAuthenticationToken client)
                    || !client.isAuthenticated()) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
            }
            var registered = client.getRegisteredClient();
            if (registered == null
                    || !registered
                            .getAuthorizationGrantTypes()
                            .contains(PersistentRegisteredClients.INTROSPECTION_ONLY)) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
            }
            quotas.require(ProtocolRequestQuota.Endpoint.INTROSPECTION, registered.getId());
            var authorization = authorizations.findByToken(request.getToken(), OAuth2TokenType.ACCESS_TOKEN);
            if (authorization == null || !belongsToResource(authorization.getAccessToken(), registered.getId())) {
                return new OAuth2TokenIntrospectionAuthenticationToken(
                        request.getToken(),
                        client,
                        OAuth2TokenIntrospection.builder().build());
            }
            Authentication result = provider.authenticate(request);
            if (result instanceof OAuth2TokenIntrospectionAuthenticationToken introspected) {
                var claims = introspected.getTokenClaims();
                if (claims != null && claims.isActive()) {
                    grants.recordUse(authorization.getRegisteredClientId(), authorization.getPrincipalName());
                }
            }
            return result;
        }

        private boolean belongsToResource(OAuth2Authorization.Token<?> token, String resource) {
            if (token == null || !token.isActive()) {
                return false;
            }
            var claims = token.getClaims();
            return claims != null && List.of(resource).equals(claims.get("aud"));
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return provider.supports(authentication);
        }
    }

    private record ExchangeResult(Authentication authentication, OAuth2AuthenticationException failure) {}
}
