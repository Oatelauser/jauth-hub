package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.security.annotation.RequiresRole;
import io.github.oatelauser.springplus.web.response.SimpleResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
@RequiresRole(role = RequiresRole.ROLE_ADMIN)
class AdminClientCatalogController {

    private static final int MAX_USERNAME_QUERY = 96;
    private final JdbcTemplate jdbc;
    private final DeveloperAccess developers;
    private final ResourceScopeCatalog catalog;
    private final FreshAuthentication fresh;

    AdminClientCatalogController(
            JdbcTemplate jdbc, DeveloperAccess developers, ResourceScopeCatalog catalog, FreshAuthentication fresh) {
        this.jdbc = jdbc;
        this.developers = developers;
        this.catalog = catalog;
        this.fresh = fresh;
    }

    @GetMapping("/developers")
    public ResponseEntity<SimpleResponse<DeveloperList>> developers(@RequestParam(defaultValue = "") String query) {
        if (query.length() > MAX_USERNAME_QUERY) {
            throw new IllegalArgumentException("Account query is too long");
        }
        String prefix = query.replace("!", "!!").replace("_", "!_").replace("%", "!%");
        var accounts = jdbc.query(
                """
                select id, username, enabled, is_admin, is_developer
                from jauth_local_account
                where lower(username) like lower(?) escape '!'
                order by username fetch first 50 rows only
                """,
                (row, index) -> new DeveloperAccount(
                        row.getString("id"),
                        row.getString("username"),
                        row.getBoolean("enabled"),
                        row.getBoolean("is_admin"),
                        row.getBoolean("is_developer")),
                prefix + "%");
        return reply(HttpStatus.OK, new DeveloperList(accounts));
    }

    @PutMapping("/developers/{id}")
    public ResponseEntity<SimpleResponse<StateView>> developer(
            Authentication authentication, @PathVariable String id, @Valid @RequestBody StateChange input) {
        fresh.require(authentication);
        developers.setDeveloper(authentication.getName(), id, input.enabled());
        return reply(HttpStatus.OK, new StateView(input.enabled()));
    }

    @GetMapping("/catalog")
    public ResponseEntity<SimpleResponse<CatalogView>> list(Authentication authentication) {
        return reply(
                HttpStatus.OK, new CatalogView(catalog.resources(), catalog.scopeDirectory(authentication.getName())));
    }

    @PostMapping("/catalog/resources")
    public ResponseEntity<SimpleResponse<IssuedResource>> resource(
            Authentication authentication, @Valid @RequestBody NewResource input) {
        fresh.require(authentication);
        var issued = catalog.createResource(authentication.getName(), input.id(), input.name());
        return reply(
                HttpStatus.CREATED,
                new IssuedResource(issued.resource(), issued.secret().value()));
    }

    @PostMapping("/catalog/scopes")
    public ResponseEntity<SimpleResponse<ResourceScopeCatalog.Scope>> scope(
            Authentication authentication, @Valid @RequestBody NewScope input) {
        fresh.require(authentication);
        return reply(
                HttpStatus.CREATED,
                catalog.createScope(
                        authentication.getName(), input.id(), input.resourceId(), input.name(), input.description()));
    }

    @PutMapping("/catalog/scopes/enabled")
    public ResponseEntity<SimpleResponse<StateView>> scopeState(
            Authentication authentication, @Valid @RequestBody ScopeStateChange input) {
        fresh.require(authentication);
        catalog.setScopeEnabled(authentication.getName(), input.id(), input.enabled());
        return reply(HttpStatus.OK, new StateView(input.enabled()));
    }

    private static <T> ResponseEntity<SimpleResponse<T>> reply(HttpStatus status, T body) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(SimpleResponse.ok(body));
    }

    record DeveloperAccount(String id, String username, boolean enabled, boolean admin, boolean developer) {}

    record DeveloperList(List<DeveloperAccount> accounts) {}

    record CatalogView(List<ResourceScopeCatalog.Resource> resources, List<ResourceScopeCatalog.Scope> scopes) {}

    record NewResource(@NotBlank String id, @NotBlank String name) {}

    record NewScope(
            @NotBlank String id,
            @NotBlank String resourceId,
            @NotBlank String name,
            @Size(max = 500) String description) {}

    record StateChange(@NotNull Boolean enabled) {}

    record ScopeStateChange(@NotBlank String id, @NotNull Boolean enabled) {}

    record StateView(boolean enabled) {}

    record IssuedResource(ResourceScopeCatalog.Resource resource, String clientSecret) {
        @Override
        public String toString() {
            return "IssuedResource[resource=" + resource.id() + ", clientSecret=<redacted>]";
        }
    }
}
