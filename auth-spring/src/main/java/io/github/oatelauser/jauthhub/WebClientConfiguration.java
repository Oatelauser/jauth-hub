package io.github.oatelauser.jauthhub;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenClaimsContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

@Configuration(proxyBeanMethods = false)
class WebClientConfiguration {

    static final String WEB_CLIENT = "example-web";
    static final String RESOURCE = GrantCatalogPolicy.EXAMPLE_RESOURCE;
    static final String READ_SCOPE = GrantCatalogPolicy.EXAMPLE_READ_SCOPE;
    private static final Pattern SECRET_HASH = Pattern.compile("\\{bcrypt}\\$2[aby]\\$(1[0-6])\\$[./A-Za-z0-9]{53}");
    private static final List<String> LOOPBACK_HOSTS = List.of("localhost", "127.0.0.1", "[::1]");

    @Bean
    ManagedClientStore managedClientStore(
            JdbcTemplate jdbc,
            DeveloperAccess access,
            ResourceScopeCatalog catalog,
            ManagedClientCredentials credentials,
            AuthServerProperties properties,
            @Value("${jauth.developer.app-quota:20}") int quota) {
        return new ManagedClientStore(jdbc, access, catalog, credentials, !properties.usesHttps(), quota);
    }

    @Bean
    RegisteredClientRepository registeredClients(
            @Value("${JAUTH_WEB_CLIENT_SECRET_HASH:}") String webSecretHash,
            @Value("${JAUTH_RESOURCE_CLIENT_SECRET_HASH:}") String resourceSecretHash,
            @Value("${JAUTH_WEB_REDIRECT_URI:http://localhost:8081/login/oauth2/code/jauth}") URI redirect,
            AuthServerProperties properties,
            TokenLifetimePolicy policy,
            ManagedClientStore clients,
            ResourceScopeCatalog catalog) {
        if (webSecretHash.isBlank() && resourceSecretHash.isBlank()) {
            return new PersistentRegisteredClients(new ConfiguredClients(Map.of()), clients, catalog, policy);
        }
        verifySecretHash("JAUTH_WEB_CLIENT_SECRET_HASH", webSecretHash);
        verifySecretHash("JAUTH_RESOURCE_CLIENT_SECRET_HASH", resourceSecretHash);
        verifyRedirect(redirect, properties.usesHttps());
        var configured = new ConfiguredClients(Map.of(
                WEB_CLIENT, webClient(webSecretHash, redirect, policy), RESOURCE, resourceClient(resourceSecretHash)));
        return new PersistentRegisteredClients(configured, clients, catalog, policy);
    }

    private RegisteredClient webClient(String secretHash, URI redirect, TokenLifetimePolicy policy) {
        return RegisteredClient.withId(WEB_CLIENT)
                .clientId(WEB_CLIENT)
                .clientName("云帆工作台")
                .clientSecret(secretHash)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri(redirect.toString())
                .scope(OidcScopes.OPENID)
                .scope(READ_SCOPE)
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .requireAuthorizationConsent(true)
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .authorizationCodeTimeToLive(Duration.ofMinutes(5))
                        .accessTokenTimeToLive(policy.accessLifetime())
                        .accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                        .refreshTokenTimeToLive(policy.refreshIdle())
                        .reuseRefreshTokens(false)
                        .build())
                .build();
    }

    private RegisteredClient resourceClient(String secretHash) {
        return RegisteredClient.withId(RESOURCE)
                .clientId(RESOURCE)
                .clientSecret(secretHash)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                // Spring requires a registered grant type. The server exposes no provider for this private type.
                .authorizationGrantType(PersistentRegisteredClients.INTROSPECTION_ONLY)
                .build();
    }

    private void verifySecretHash(String variable, String secretHash) {
        if (!SECRET_HASH.matcher(secretHash).matches()) {
            throw new IllegalArgumentException(variable + " must contain a {bcrypt} hash with cost 10 through 16");
        }
    }

    private void verifyRedirect(URI redirect, boolean production) {
        boolean https = "https".equals(redirect.getScheme());
        boolean loopback = "http".equals(redirect.getScheme())
                && redirect.getHost() != null
                && LOOPBACK_HOSTS.contains(redirect.getHost());
        boolean acceptedOrigin = https || (!production && loopback);
        boolean queryOrFragment = redirect.getRawQuery() != null || redirect.getRawFragment() != null;
        boolean unexpectedPath = !"/login/oauth2/code/jauth".equals(redirect.getRawPath());
        if (!acceptedOrigin || invalidAuthority(redirect) || queryOrFragment || unexpectedPath) {
            throw new IllegalArgumentException(
                    "JAUTH_WEB_REDIRECT_URI must be the exact HTTPS example callback, or a local HTTP callback");
        }
    }

    private static boolean invalidAuthority(URI redirect) {
        boolean invalidPort = redirect.getPort() == 0 || redirect.getPort() > 65535;
        return redirect.getHost() == null || redirect.getRawUserInfo() != null || invalidPort;
    }

    @Bean
    OAuth2TokenCustomizer<OAuth2TokenClaimsContext> resourceAudience(TokenFamilies families) {
        return context -> {
            context.getClaims()
                    .audience(new ArrayList<>(List.of(GrantCatalogPolicy.target(context.getRegisteredClient()))));
            if (AuthorizationGrantType.REFRESH_TOKEN.equals(context.getAuthorizationGrantType())) {
                capRefreshedAccess(context, families);
            }
        };
    }

    private static void capRefreshedAccess(OAuth2TokenClaimsContext context, TokenFamilies families) {
        var authorization = context.getAuthorization();
        if (authorization == null) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
        }
        Instant deadline = families.deadline(authorization.getId())
                .orElseThrow(() -> new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT));
        var builder = context.getClaims();
        var claims = builder.build();
        var issuedAt = claims.getClaimAsInstant(JwtClaimNames.IAT);
        var expiresAt = claims.getClaimAsInstant(JwtClaimNames.EXP);
        if (issuedAt != null && !deadline.isAfter(issuedAt)) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
        }
        if (expiresAt != null && deadline.isBefore(expiresAt)) {
            builder.expiresAt(deadline);
        }
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> idTokenLifetime() {
        return context -> {
            var claims = context.getClaims();
            var issuedAt = claims.build().getIssuedAt();
            if (issuedAt != null) {
                claims.expiresAt(issuedAt.plus(SigningKeyProperties.ID_TOKEN_LIFETIME));
            }
            var principal = context.getPrincipal();
            if (principal != null
                    && principal.getDetails() instanceof Map<?, ?> details
                    && details.get(BrowserSessionLifetimeFilter.AUTH_TIME) instanceof String authenticationTime) {
                claims.claim(
                        IdTokenClaimNames.AUTH_TIME,
                        Instant.parse(authenticationTime).getEpochSecond());
            }
        };
    }

    private record ConfiguredClients(Map<String, RegisteredClient> registrations)
            implements RegisteredClientRepository {
        @Override
        public void save(RegisteredClient client) {
            throw new UnsupportedOperationException("Clients are managed by deployment configuration");
        }

        @Override
        public RegisteredClient findById(String id) {
            return registrations.get(id);
        }

        @Override
        public RegisteredClient findByClientId(String clientId) {
            return registrations.get(clientId);
        }
    }
}
