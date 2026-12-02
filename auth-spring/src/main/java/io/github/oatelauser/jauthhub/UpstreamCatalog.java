package io.github.oatelauser.jauthhub;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.OptionalLong;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;

@Component
final class UpstreamCatalog {

    private static final String GOOGLE_ISSUER = "https://accounts.google.com";
    private static final List<Provider> PROVIDERS =
            List.of(new Provider("github", "GitHub"), new Provider("google", "Google"));
    private final ObjectProvider<ClientRegistrationRepository> registrations;
    private final UpstreamRuntimeRegistry runtime;
    private final UpstreamProviderStore providers;
    private final boolean trustDeployedGoogleEmail;

    UpstreamCatalog(
            ObjectProvider<ClientRegistrationRepository> registrations,
            UpstreamRuntimeRegistry runtime,
            UpstreamProviderStore providers,
            @Value("${JAUTH_TRUST_GOOGLE_VERIFIED_EMAIL:false}") boolean trustDeployedGoogleEmail) {
        this.registrations = registrations;
        this.runtime = runtime;
        this.providers = providers;
        this.trustDeployedGoogleEmail = trustDeployedGoogleEmail;
    }

    List<Provider> knownProviders() {
        var entries = LinkedHashMap.<String, Provider>newLinkedHashMap(PROVIDERS.size());
        PROVIDERS.forEach(provider -> entries.put(provider.id(), provider));
        providers.list().stream()
                .filter(provider -> !runtime.isDeployed(provider.id()))
                .forEach(provider -> entries.put(provider.id(), new Provider(provider.id(), provider.displayName())));
        return List.copyOf(entries.values());
    }

    List<Provider> enabledProviders() {
        return knownProviders().stream()
                .filter(provider -> enabled(provider.id()))
                .toList();
    }

    boolean enabled(String id) {
        return registration(id) != null;
    }

    String label(String id) {
        return knownProviders().stream()
                .filter(provider -> provider.id().equals(id))
                .findFirst()
                .orElseThrow()
                .name();
    }

    boolean matchesVersion(String id, long version) {
        OptionalLong active = availableVersion(id);
        return active.isPresent() && active.getAsLong() == version;
    }

    OptionalLong availableVersion(String id) {
        var registration = registration(id);
        return registration == null
                ? OptionalLong.empty()
                : OptionalLong.of(UpstreamRuntimeRegistry.versionOf(registration));
    }

    private ClientRegistration registration(String id) {
        return knownId(id) ? registrations.getObject().findByRegistrationId(id) : null;
    }

    boolean trustVerifiedEmail(UpstreamIdentity identity) {
        var id = identity.providerId();
        if (runtime.isDeployed(id)) {
            return trustDeployedGoogleEmail
                    && UpstreamProviderConfiguration.GOOGLE.equals(id)
                    && GOOGLE_ISSUER.equals(identity.issuer());
        }
        return providers
                .find(id)
                .filter(UpstreamProviderStore.Provider::trustVerifiedEmail)
                .filter(providers::enabledForLogin)
                .filter(provider -> provider.issuer().equals(identity.issuer()))
                .isPresent();
    }

    static boolean knownId(String id) {
        return UpstreamProviderConfiguration.GITHUB.equals(id)
                || UpstreamProviderConfiguration.GOOGLE.equals(id)
                || UpstreamProviderConfiguration.genericId(id);
    }

    record Provider(String id, String name) {}
}
