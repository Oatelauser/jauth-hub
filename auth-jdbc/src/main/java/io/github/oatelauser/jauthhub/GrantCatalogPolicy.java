package io.github.oatelauser.jauthhub;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.stereotype.Component;

@Component
final class GrantCatalogPolicy {

    static final String USER_INFO = "userinfo";
    static final String EXAMPLE_RESOURCE = "example-api";
    static final String EXAMPLE_READ_SCOPE = "example.read";
    private static final String CLIENT_REVISION = "jauth-client-revision";
    private static final String SCOPE_REVISIONS = "jauth-scope-revisions";

    private final ManagedClientStore clients;
    private final ResourceScopeCatalog catalog;

    GrantCatalogPolicy(ManagedClientStore clients, ResourceScopeCatalog catalog) {
        this.clients = clients;
        this.catalog = catalog;
    }

    boolean lockAuthorizedClient(String clientId) {
        return clients.byClientId(clientId)
                .map(app -> clients.lockActiveVersion(app.id()).isPresent())
                .orElse(true);
    }

    boolean lockAuthenticatedClient(RegisteredClient registered) {
        Object presented = registered.getClientSettings().getSetting(PersistentRegisteredClients.CLIENT_VERSION);
        if (presented == null) {
            return true;
        }
        return clients.lockActiveVersion(registered.getId())
                .filter(presented::equals)
                .isPresent();
    }

    OAuth2Authorization stamp(OAuth2Authorization authorization) {
        if (authorization.getAttribute(CLIENT_REVISION) != null) {
            return authorization;
        }
        var app = clients.byId(authorization.getRegisteredClientId()).orElse(null);
        if (app == null) {
            return authorization;
        }
        var scopes = scopes(authorization);
        var versions = HashMap.<String, String>newHashMap(scopes.size());
        for (String scope : scopes) {
            versions.put(scope, revision(scope));
        }
        return OAuth2Authorization.from(authorization)
                .attribute(CLIENT_REVISION, Long.toString(app.securityVersion()))
                .attribute(SCOPE_REVISIONS, versions)
                .build();
    }

    boolean isCurrent(OAuth2Authorization authorization) {
        Object savedRevision = authorization.getAttribute(CLIENT_REVISION);
        var app = clients.byId(authorization.getRegisteredClientId()).orElse(null);
        if (app == null) {
            return savedRevision == null;
        }
        if (!app.enabled()
                || !Long.toString(app.securityVersion()).equals(savedRevision)
                || catalog.byId(app.resourceId())
                        .filter(ResourceScopeCatalog.Resource::enabled)
                        .isEmpty()) {
            return false;
        }
        Object savedScopes = authorization.getAttribute(SCOPE_REVISIONS);
        return savedScopes instanceof Map<?, ?> revisions
                && scopes(authorization).stream().allMatch(scope -> matchesRevision(scope, revisions));
    }

    List<String> advertisedScopes() {
        var published = new TreeSet<>(Set.of("openid", EXAMPLE_READ_SCOPE));
        catalog.resources().stream()
                .filter(ResourceScopeCatalog.Resource::enabled)
                .flatMap(resource -> catalog.scopes(resource.id()).stream())
                .map(ResourceScopeCatalog.Scope::id)
                .forEach(published::add);
        return List.copyOf(published);
    }

    static String target(RegisteredClient client) {
        Object configured = client.getClientSettings().getSetting(PersistentRegisteredClients.TARGET_RESOURCE);
        return configured instanceof String resource ? resource : EXAMPLE_RESOURCE;
    }

    private static Set<String> scopes(OAuth2Authorization authorization) {
        Set<String> granted = authorization.getAuthorizedScopes();
        if (!granted.isEmpty()) {
            return granted;
        }
        OAuth2AuthorizationRequest requested = authorization.getAttribute(OAuth2AuthorizationRequest.class.getName());
        return requested == null ? Set.of() : requested.getScopes();
    }

    private boolean matchesRevision(String scope, Map<?, ?> revisions) {
        return catalog.scope(scope)
                .filter(ResourceScopeCatalog.Scope::enabled)
                .filter(current -> Long.toString(current.securityVersion()).equals(revisions.get(scope)))
                .isPresent();
    }

    private String revision(String scope) {
        return catalog.scope(scope)
                .filter(ResourceScopeCatalog.Scope::enabled)
                .map(current -> Long.toString(current.securityVersion()))
                .orElseThrow(() -> new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_SCOPE));
    }
}
