package io.github.oatelauser.jauthhub;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenIntrospection;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;

final class WebProtocol {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final OAuth2AuthorizationService authorizations;

    WebProtocol(JdbcTemplate jdbc, TransactionTemplate transaction, OAuth2AuthorizationService authorizations) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.authorizations = authorizations;
    }

    void configure(OAuth2AuthorizationServerConfigurer server) {
        server.clientAuthentication(endpoint ->
                endpoint.authenticationProviders(providers -> providers.forEach(provider -> {
                    if (provider instanceof ClientSecretAuthenticationProvider clientSecrets) {
                        clientSecrets.setPasswordEncoder(PasswordEncoderFactories.createDelegatingPasswordEncoder());
                    }
                })));
        server.authorizationServerMetadataEndpoint(endpoint -> endpoint.authorizationServerMetadataCustomizer(
                metadata -> metadata.claims(WebProtocol::describeCapabilities)));
        server.oidc(oidc -> oidc.providerConfigurationEndpoint(endpoint -> endpoint.providerConfigurationCustomizer(
                metadata -> metadata.claims(WebProtocol::describeCapabilities))));
        server.tokenEndpoint(endpoint -> endpoint.authenticationProviders(providers ->
                providers.replaceAll(provider -> provider instanceof OAuth2AuthorizationCodeAuthenticationProvider
                        ? new CodeExchange(provider)
                        : provider)));
        server.tokenIntrospectionEndpoint(endpoint -> endpoint.authenticationProviders(providers ->
                providers.replaceAll(provider -> provider instanceof OAuth2TokenIntrospectionAuthenticationProvider
                        ? new ResourceIntrospection(provider)
                        : provider)));
    }

    private static void describeCapabilities(Map<String, Object> claims) {
        claims.put("grant_types_supported", List.of("authorization_code"));
        claims.put("scopes_supported", List.of("openid", WebClientConfiguration.READ_SCOPE));
        for (String endpoint : List.of("token", "introspection", "revocation")) {
            claims.put(endpoint + "_endpoint_auth_methods_supported", List.of("client_secret_basic"));
        }
        claims.remove("tls_client_certificate_bound_access_tokens");
        claims.remove("dpop_signing_alg_values_supported");
    }

    private final class CodeExchange implements AuthenticationProvider {
        private final AuthenticationProvider provider;

        private CodeExchange(AuthenticationProvider provider) {
            this.provider = provider;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            var exchange = (OAuth2AuthorizationCodeAuthenticationToken) authentication;
            var result = transaction.execute(status -> {
                jdbc.queryForList(
                        "SELECT id FROM oauth2_authorization WHERE authorization_code_value = ? FOR UPDATE",
                        String.class,
                        DigestAuthorizationServiceImpl.digest(exchange.getCode()));
                try {
                    return new ExchangeResult(provider.authenticate(exchange), null);
                } catch (OAuth2AuthenticationException exception) {
                    // The standard provider invalidates previously issued tokens on code reuse.
                    // Commit that invalidation before returning the protocol error.
                    return new ExchangeResult(null, exception);
                }
            });
            if (result.failure() != null) {
                throw result.failure();
            }
            return result.authentication();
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
            if (registered == null || !WebClientConfiguration.RESOURCE.equals(registered.getClientId())) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
            }
            var authorization = authorizations.findByToken(request.getToken(), OAuth2TokenType.ACCESS_TOKEN);
            var token = authorization != null ? authorization.getAccessToken() : null;
            if (!belongsToResource(token)) {
                return new OAuth2TokenIntrospectionAuthenticationToken(
                        request.getToken(),
                        client,
                        OAuth2TokenIntrospection.builder().build());
            }
            return provider.authenticate(request);
        }

        private boolean belongsToResource(OAuth2Authorization.Token<?> token) {
            if (token == null || !token.isActive()) {
                return false;
            }
            var claims = token.getClaims();
            return claims != null && List.of(WebClientConfiguration.RESOURCE).equals(claims.get("aud"));
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return provider.supports(authentication);
        }
    }

    private record ExchangeResult(Authentication authentication, OAuth2AuthenticationException failure) {}
}
