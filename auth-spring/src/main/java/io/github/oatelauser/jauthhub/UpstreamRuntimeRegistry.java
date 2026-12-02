package io.github.oatelauser.jauthhub;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.OidcScopes;

final class UpstreamRuntimeRegistry implements ClientRegistrationRepository {

    private static final int DEFAULT_PROVIDER_CAPACITY = 4;
    static final String VERSION = "jauth-provider-version";
    private final Map<String, ClientRegistration> deployment;
    private final Map<String, Entry> observed = new ConcurrentHashMap<>(DEFAULT_PROVIDER_CAPACITY);
    private final UpstreamProviderStore store;
    private final AuthServerProperties properties;

    UpstreamRuntimeRegistry(
            Map<String, ClientRegistration> deployment, UpstreamProviderStore store, AuthServerProperties properties) {
        this.deployment = Map.copyOf(deployment);
        this.store = store;
        this.properties = properties;
    }

    List<ClientRegistration> deployed() {
        return deployment.values().stream().toList();
    }

    boolean isDeployed(String id) {
        return deployment.containsKey(id);
    }

    @Override
    public ClientRegistration findByRegistrationId(String id) {
        if (id == null) {
            return null;
        }
        var fixed = deployment.get(id);
        if (fixed != null) {
            return fixed;
        }
        var provider = store.find(id).filter(store::enabledForLogin).orElse(null);
        if (provider == null) {
            observed.remove(id);
            return null;
        }
        var current = observed.get(id);
        if (current != null && current.version() == provider.version()) {
            return current.registration();
        }
        return readRegistration(id);
    }

    private ClientRegistration readRegistration(String id) {
        try {
            var credentials = store.loginCredentials(id).orElse(null);
            if (credentials == null) {
                return null;
            }
            var configured = project(credentials);
            observed.put(id, new Entry(credentials.provider().version(), configured));
            return configured;
        } catch (UpstreamConfigurationException ex) {
            if (ex.reason() != UpstreamConfigurationException.Reason.CREDENTIALS_UNAVAILABLE) {
                throw ex;
            }
            observed.remove(id);
            return null;
        }
    }

    private ClientRegistration project(UpstreamProviderStore.LoginCredentials credentials) {
        var provider = credentials.provider();
        var endpoints = provider.endpoints();
        var builder = ClientRegistration.withRegistrationId(provider.id())
                .clientName(provider.displayName())
                .clientId(provider.clientId())
                .clientSecret(credentials.clientSecret())
                .clientAuthenticationMethod(
                        endpoints.clientSecretPost()
                                ? ClientAuthenticationMethod.CLIENT_SECRET_POST
                                : ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationUri(endpoints.authorizationUri().toString())
                .tokenUri(endpoints.tokenUri().toString())
                .providerConfigurationMetadata(Map.of(VERSION, provider.version()))
                .redirectUri(properties.issuer() + UpstreamProviderConfiguration.CALLBACK_PATH + "/" + provider.id());
        if (provider.kind() == UpstreamProviderStore.Kind.GITHUB) {
            return builder.userInfoUri(endpoints.userInfoUri().toString())
                    .userNameAttributeName("id")
                    .scope("read:user")
                    .build();
        }
        return projectOidc(provider, builder);
    }

    private static ClientRegistration projectOidc(
            UpstreamProviderStore.Provider provider, ClientRegistration.Builder builder) {
        var endpoints = provider.endpoints();
        if (endpoints.userInfoUri() != null) {
            builder.userInfoUri(endpoints.userInfoUri().toString());
        }
        var scopes = provider.kind() == UpstreamProviderStore.Kind.GOOGLE || provider.trustVerifiedEmail()
                ? List.of(OidcScopes.OPENID, OidcScopes.EMAIL)
                : List.of(OidcScopes.OPENID);
        return builder.issuerUri(provider.issuer())
                .jwkSetUri(endpoints.jwkSetUri().toString())
                .userNameAttributeName("sub")
                .scope(scopes)
                .build();
    }

    private record Entry(long version, ClientRegistration registration) {}

    static long versionOf(ClientRegistration registration) {
        Object value =
                registration.getProviderDetails().getConfigurationMetadata().get(VERSION);
        return value instanceof Long version ? version : 0;
    }
}
