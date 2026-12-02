package io.github.oatelauser.jauthhub;

import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

final class PersistentRegisteredClients implements RegisteredClientRepository {

    static final String CLIENT_VERSION = "settings.client.jauth-security-version";
    static final String TARGET_RESOURCE = "settings.client.jauth-target-resource";
    static final AuthorizationGrantType INTROSPECTION_ONLY = new AuthorizationGrantType("urn:jauth:introspection-only");

    private final RegisteredClientRepository configured;
    private final ManagedClientStore store;
    private final ResourceScopeCatalog catalog;
    private final TokenLifetimePolicy policy;

    PersistentRegisteredClients(
            RegisteredClientRepository configured,
            ManagedClientStore store,
            ResourceScopeCatalog catalog,
            TokenLifetimePolicy policy) {
        this.configured = configured;
        this.store = store;
        this.catalog = catalog;
        this.policy = policy;
    }

    @Override
    public void save(RegisteredClient client) {
        throw new UnsupportedOperationException("Use the application registration service");
    }

    @Override
    public RegisteredClient findById(String id) {
        var builtIn = configured.findById(id);
        if (builtIn != null) {
            return builtIn;
        }
        var app = store.byId(id).orElse(null);
        return app != null
                ? application(app)
                : catalog.byId(id).map(this::resource).orElse(null);
    }

    @Override
    public RegisteredClient findByClientId(String clientId) {
        var builtIn = configured.findByClientId(clientId);
        if (builtIn != null) {
            return builtIn;
        }
        var app = store.byClientId(clientId).orElse(null);
        return app != null
                ? application(app)
                : catalog.byClientId(clientId).map(this::resource).orElse(null);
    }

    private RegisteredClient application(ManagedClientStore.ManagedClient app) {
        if (!app.enabled()
                || catalog.byId(app.resourceId())
                        .filter(ResourceScopeCatalog.Resource::enabled)
                        .isEmpty()) {
            return null;
        }
        var builder = RegisteredClient.withId(app.id())
                .clientId(app.clientId())
                .clientName(app.name())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUris(uris -> uris.addAll(app.redirectUris()))
                .scopes(scopes -> scopes.addAll(activeScopes(app)))
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .requireAuthorizationConsent(true)
                        .setting(CLIENT_VERSION, app.securityVersion())
                        .setting(TARGET_RESOURCE, app.resourceId())
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .authorizationCodeTimeToLive(Duration.ofMinutes(5))
                        .accessTokenTimeToLive(policy.accessLifetime())
                        .accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                        .refreshTokenTimeToLive(policy.refreshIdle())
                        .reuseRefreshTokens(false)
                        .build());
        if (app.kind() == ManagedClientStore.Kind.PUBLIC) {
            return builder.clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                    .build();
        }
        var hashes = store.activeCredentialHashes(app.id());
        if (hashes.isEmpty()) {
            return null;
        }
        return builder.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret(ManagedClientPasswords.encodeActiveHashes(hashes))
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .build();
    }

    private Set<String> activeScopes(ManagedClientStore.ManagedClient app) {
        return catalog.scopes(app.resourceId()).stream()
                .map(ResourceScopeCatalog.Scope::id)
                .filter(app.scopes()::contains)
                .collect(Collectors.toSet());
    }

    private RegisteredClient resource(ResourceScopeCatalog.Resource resource) {
        if (!resource.enabled() || resource.introspectionClientId() == null) {
            return null;
        }
        return catalog.resourceCredentialHash(resource.id())
                .map(hash -> RegisteredClient.withId(resource.id())
                        .clientId(resource.introspectionClientId())
                        .clientName(resource.name())
                        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                        .clientSecret(hash)
                        .authorizationGrantType(INTROSPECTION_ONLY)
                        .build())
                .orElse(null);
    }
}
