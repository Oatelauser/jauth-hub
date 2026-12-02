package io.github.oatelauser.jauthhub;

import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;

@Component
final class UpstreamCatalog {

    private static final List<Provider> PROVIDERS =
            List.of(new Provider("github", "GitHub"), new Provider("google", "Google"));
    private final ObjectProvider<ClientRegistrationRepository> registrations;

    UpstreamCatalog(ObjectProvider<ClientRegistrationRepository> registrations) {
        this.registrations = registrations;
    }

    List<Provider> knownProviders() {
        return PROVIDERS;
    }

    List<Provider> enabledProviders() {
        return PROVIDERS.stream().filter(provider -> enabled(provider.id())).toList();
    }

    boolean enabled(String id) {
        var repository = registrations.getIfAvailable();
        return repository != null
                && PROVIDERS.stream().anyMatch(provider -> provider.id().equals(id))
                && repository.findByRegistrationId(id) != null;
    }

    String label(String id) {
        return PROVIDERS.stream()
                .filter(provider -> provider.id().equals(id))
                .findFirst()
                .orElseThrow()
                .name();
    }

    record Provider(String id, String name) {}
}
