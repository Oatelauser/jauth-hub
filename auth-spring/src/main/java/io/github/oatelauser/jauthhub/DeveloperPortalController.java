package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.web.response.SimpleResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/developer")
final class DeveloperPortalController {

    private final DeveloperAccess access;
    private final ManagedClientStore clients;
    private final ManagedApplicationActions applications;
    private final ResourceScopeCatalog catalog;
    private final FreshAuthentication fresh;

    DeveloperPortalController(
            DeveloperAccess access,
            ManagedClientStore clients,
            ManagedApplicationActions applications,
            ResourceScopeCatalog catalog,
            FreshAuthentication fresh) {
        this.access = access;
        this.clients = clients;
        this.applications = applications;
        this.catalog = catalog;
        this.fresh = fresh;
    }

    @GetMapping("/context")
    ResponseEntity<SimpleResponse<DeveloperContext>> context(Authentication authentication) {
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        return ok(new DeveloperContext(access.canManage(authentication.getName()), admin));
    }

    @GetMapping("/apps")
    ResponseEntity<SimpleResponse<ApplicationList>> list(Authentication authentication) {
        var owned = clients.listOwned(authentication.getName()).stream()
                .map(this::view)
                .toList();
        var resources = catalog.resources().stream()
                .filter(ResourceScopeCatalog.Resource::enabled)
                .map(resource -> new ResourceView(
                        resource.id(),
                        resource.name(),
                        catalog.scopes(resource.id()).stream()
                                .map(scope -> new ScopeView(scope.id(), scope.name(), scope.description()))
                                .toList()))
                .toList();
        return ok(new ApplicationList(owned, resources));
    }

    @PostMapping("/apps")
    ResponseEntity<SimpleResponse<IssuedApplication>> create(
            Authentication authentication, @Valid @RequestBody CreateApplication input) {
        fresh.require(authentication);
        var draft = new ManagedClientStore.ClientDraft(
                input.name(), kind(input.profile()), input.resourceId(), input.redirectUris(), input.scopes());
        return reply(HttpStatus.CREATED, issued(applications.create(authentication.getName(), draft)));
    }

    @PutMapping("/apps/{id}")
    ResponseEntity<SimpleResponse<ApplicationView>> update(
            Authentication authentication, @PathVariable String id, @Valid @RequestBody UpdateApplication input) {
        fresh.require(authentication);
        var changes = new ManagedClientStore.ClientUpdate(input.name(), input.redirectUris(), input.scopes());
        return ok(view(applications.update(authentication.getName(), id, changes)));
    }

    @PostMapping("/apps/{id}/rotate")
    ResponseEntity<SimpleResponse<IssuedApplication>> rotate(Authentication authentication, @PathVariable String id) {
        fresh.require(authentication);
        return ok(issued(applications.rotate(authentication.getName(), id)));
    }

    @PostMapping("/apps/{id}/replace-secret")
    ResponseEntity<SimpleResponse<IssuedApplication>> replace(Authentication authentication, @PathVariable String id) {
        fresh.require(authentication);
        return ok(issued(applications.replace(authentication.getName(), id)));
    }

    @PostMapping("/apps/{id}/disable")
    ResponseEntity<SimpleResponse<ApplicationView>> disable(Authentication authentication, @PathVariable String id) {
        fresh.require(authentication);
        return ok(view(applications.setEnabled(authentication.getName(), id, false)));
    }

    @PostMapping("/apps/{id}/enable")
    ResponseEntity<SimpleResponse<ApplicationView>> enable(Authentication authentication, @PathVariable String id) {
        fresh.require(authentication);
        return ok(view(applications.setEnabled(authentication.getName(), id, true)));
    }

    private ApplicationView view(ManagedClientStore.ManagedClient application) {
        return new ApplicationView(
                application.id(),
                application.clientId(),
                application.name(),
                application.kind().name().toLowerCase(Locale.ROOT),
                application.resourceId(),
                application.redirectUris().stream().sorted().toList(),
                application.scopes().stream().sorted().toList(),
                application.enabled(),
                clients.activeCredentialHashes(application.id()).size());
    }

    private IssuedApplication issued(ManagedClientStore.IssuedClient result) {
        var secret = result.secret();
        return new IssuedApplication(
                view(result.client()),
                secret == null ? null : secret.value(),
                secret == null ? null : secret.previousValidUntil());
    }

    private static ManagedClientStore.Kind kind(String profile) {
        return switch (profile) {
            case "confidential" -> ManagedClientStore.Kind.CONFIDENTIAL;
            case "public" -> ManagedClientStore.Kind.PUBLIC;
            default -> throw new IllegalArgumentException("Unsupported client profile");
        };
    }

    private static <T> ResponseEntity<SimpleResponse<T>> ok(T body) {
        return reply(HttpStatus.OK, body);
    }

    private static <T> ResponseEntity<SimpleResponse<T>> reply(HttpStatus status, T body) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(SimpleResponse.ok(body));
    }

    record DeveloperContext(boolean canManage, boolean admin) {}

    record ApplicationList(List<ApplicationView> applications, List<ResourceView> resources) {}

    record ResourceView(String id, String name, List<ScopeView> scopes) {}

    record ScopeView(String id, String label, String description) {}

    record ApplicationView(
            String id,
            String clientId,
            String name,
            String profile,
            String resourceId,
            List<String> redirectUris,
            List<String> scopes,
            boolean enabled,
            int activeCredentials) {}

    record IssuedApplication(ApplicationView application, String clientSecret, OffsetDateTime previousValidUntil) {
        @Override
        public String toString() {
            return "IssuedApplication[application=" + application.id() + ", clientSecret=<redacted>]";
        }
    }

    record CreateApplication(
            @NotBlank String name,
            @NotBlank String profile,
            @NotBlank String resourceId,
            @NotNull Set<String> redirectUris,
            @NotNull Set<String> scopes) {}

    record UpdateApplication(
            @NotBlank String name,
            @NotNull Set<String> redirectUris,
            @NotNull Set<String> scopes) {}
}
