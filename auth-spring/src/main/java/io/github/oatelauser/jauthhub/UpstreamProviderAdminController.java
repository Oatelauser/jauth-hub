package io.github.oatelauser.jauthhub;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.oatelauser.springplus.security.annotation.RequiresRole;
import io.github.oatelauser.springplus.web.response.SimpleResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/providers")
@RequiresRole(role = RequiresRole.ROLE_ADMIN)
class UpstreamProviderAdminController {

    private final UpstreamProviderStore providers;
    private final UpstreamRuntimeRegistry registry;
    private final TrustedOidcDiscovery trusted;
    private final UpstreamCatalog catalog;
    private final AuthServerProperties properties;
    private final FreshAuthentication fresh;
    private final boolean trustDeployedGoogle;

    UpstreamProviderAdminController(
            UpstreamProviderStore providers,
            UpstreamRuntimeRegistry registry,
            TrustedOidcDiscovery trusted,
            UpstreamCatalog catalog,
            AuthServerProperties properties,
            FreshAuthentication fresh,
            @Value("${JAUTH_TRUST_GOOGLE_VERIFIED_EMAIL:false}") boolean trustDeployedGoogle) {
        this.providers = providers;
        this.registry = registry;
        this.trusted = trusted;
        this.catalog = catalog;
        this.properties = properties;
        this.fresh = fresh;
        this.trustDeployedGoogle = trustDeployedGoogle;
    }

    @GetMapping
    public ResponseEntity<SimpleResponse<ProviderList>> list() {
        var configured = registry.deployed().stream().map(this::viewDeployed);
        var database = providers.list().stream()
                .filter(provider -> !registry.isDeployed(provider.id()))
                .map(this::viewDatabase);
        return reply(
                HttpStatus.OK,
                new ProviderList(Stream.concat(configured, database).toList(), trusted.allowedIssuers()));
    }

    @PostMapping
    public ResponseEntity<SimpleResponse<ProviderView>> create(
            Authentication authentication, @Valid @RequestBody NewProvider input) {
        requireChange(authentication, input.id());
        var draft = new UpstreamProviderStore.CreateDraft(
                input.id(),
                UpstreamProviderStore.Kind.valueOf(input.kind().toUpperCase(Locale.ROOT)),
                input.displayName(),
                input.issuer(),
                input.clientId(),
                input.clientSecret(),
                input.enabled(),
                input.trustVerifiedEmail());
        return reply(HttpStatus.CREATED, viewDatabase(providers.create(authentication.getName(), draft)));
    }

    @PutMapping("/{id}")
    public ResponseEntity<SimpleResponse<ProviderView>> update(
            Authentication authentication, @PathVariable String id, @Valid @RequestBody ProviderChange input) {
        requireChange(authentication, id);
        var updated = new UpstreamProviderStore.UpdateDraft(
                input.displayName(),
                input.clientId(),
                input.clientSecret(),
                input.enabled(),
                input.trustVerifiedEmail());
        return reply(
                HttpStatus.OK,
                viewDatabase(providers.update(authentication.getName(), id, input.expectedVersion(), updated)));
    }

    @PutMapping("/{id}/enabled")
    public ResponseEntity<SimpleResponse<ProviderView>> enable(
            Authentication authentication, @PathVariable String id, @Valid @RequestBody EnabledChange input) {
        requireChange(authentication, id);
        return reply(
                HttpStatus.OK,
                viewDatabase(
                        providers.setEnabled(authentication.getName(), id, input.expectedVersion(), input.enabled())));
    }

    private void requireChange(Authentication authentication, String id) {
        fresh.require(authentication);
        if (registry.isDeployed(id)) {
            throw new ReadOnlyProviderException();
        }
    }

    private ProviderView viewDatabase(UpstreamProviderStore.Provider provider) {
        return new ProviderView(
                provider.id(),
                provider.kind().name().toLowerCase(Locale.ROOT),
                provider.displayName(),
                provider.issuer(),
                provider.clientId(),
                provider.enabled(),
                provider.trustVerifiedEmail(),
                provider.version(),
                "database",
                callback(provider.id()),
                true,
                catalog.enabled(provider.id()));
    }

    private ProviderView viewDeployed(ClientRegistration registration) {
        String id = registration.getRegistrationId();
        boolean google = UpstreamProviderConfiguration.GOOGLE.equals(id);
        String issuer = google ? registration.getProviderDetails().getIssuerUri() : "https://github.com";
        return new ProviderView(
                id,
                id,
                registration.getClientName(),
                issuer,
                registration.getClientId(),
                true,
                google && trustDeployedGoogle,
                0,
                "deployment",
                registration.getRedirectUri(),
                true,
                true);
    }

    private String callback(String id) {
        return properties.issuer() + UpstreamProviderConfiguration.CALLBACK_PATH + "/" + id;
    }

    private static <T> ResponseEntity<SimpleResponse<T>> reply(HttpStatus status, T body) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(SimpleResponse.ok(body));
    }

    record ProviderList(List<ProviderView> providers, List<String> allowedIssuers) {}

    record ProviderView(
            String id,
            String kind,
            String displayName,
            String issuer,
            String clientId,
            boolean enabled,
            boolean trustVerifiedEmail,
            long version,
            String source,
            String callbackUri,
            boolean hasSecret,
            boolean available) {}

    record NewProvider(
            @NotBlank String id,
            @NotBlank String kind,
            @NotBlank String displayName,
            String issuer,
            @NotBlank String clientId,

            @NotBlank @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            String clientSecret,

            @NotNull Boolean enabled,
            @NotNull Boolean trustVerifiedEmail) {
        @Override
        public String toString() {
            return "NewProvider[id=" + id + "]";
        }
    }

    record ProviderChange(
            @NotNull @Min(0) Long expectedVersion,
            @NotBlank String displayName,
            @NotBlank String clientId,

            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            String clientSecret,

            @NotNull Boolean enabled,
            @NotNull Boolean trustVerifiedEmail) {
        @Override
        public String toString() {
            return "ProviderChange[version=" + expectedVersion + "]";
        }
    }

    record EnabledChange(
            @NotNull @Min(0) Long expectedVersion, @NotNull Boolean enabled) {}

    static final class ReadOnlyProviderException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
