package io.github.oatelauser.jauthhub;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class ResourceScopeCatalog {

    static final String USERINFO = "userinfo";
    private static final Set<String> RESERVED_RESOURCES = Set.of(USERINFO, "example-api");
    private static final String EXAMPLE_SCOPE = "example.read";
    private static final String RESOURCE_COLUMNS = "id, resource_name, introspection_client_id, enabled";
    private static final String SCOPE_SELECT = """
            select scope_id, resource_id, display_name, description, enabled, security_version
            from jauth_oauth_scope
            """;

    private final JdbcTemplate jdbc;
    private final DeveloperAccess access;
    private final ManagedClientCredentials credentials;

    ResourceScopeCatalog(JdbcTemplate jdbc, DeveloperAccess access, ManagedClientCredentials credentials) {
        this.jdbc = jdbc;
        this.access = access;
        this.credentials = credentials;
    }

    Optional<Resource> byId(String id) {
        return jdbc
                .query(
                        "select " + RESOURCE_COLUMNS + " from jauth_api_resource where id = ?",
                        ResourceScopeCatalog::readResource,
                        id)
                .stream()
                .findFirst();
    }

    Optional<Resource> byClientId(String clientId) {
        return jdbc
                .query(
                        "select " + RESOURCE_COLUMNS + " from jauth_api_resource where introspection_client_id = ?",
                        ResourceScopeCatalog::readResource,
                        clientId)
                .stream()
                .findFirst();
    }

    List<Resource> resources() {
        return jdbc.query(
                "select " + RESOURCE_COLUMNS + " from jauth_api_resource where enabled = true order by id",
                ResourceScopeCatalog::readResource);
    }

    List<Scope> scopes(String resourceId) {
        return jdbc.query(SCOPE_SELECT + """
                where enabled = true and (resource_id is null or resource_id = ?)
                  and exists (select 1 from jauth_api_resource where id = ? and enabled = true)
                order by scope_id
                """, ResourceScopeCatalog::readScope, resourceId, resourceId);
    }

    List<Scope> scopeDirectory(String actor) {
        access.requireAdministrator(actor);
        return jdbc.query(SCOPE_SELECT + "order by scope_id", ResourceScopeCatalog::readScope);
    }

    Optional<Scope> scope(String id) {
        return jdbc.query(SCOPE_SELECT + "where scope_id = ?", ResourceScopeCatalog::readScope, id).stream()
                .findFirst();
    }

    Optional<String> resourceCredentialHash(String id) {
        return jdbc.queryForList("""
                select introspection_secret_hash from jauth_api_resource
                where id = ? and enabled = true and introspection_secret_hash is not null
                """, String.class, id).stream().findFirst();
    }

    @Transactional(rollbackFor = Exception.class)
    public IssuedResource createResource(String actor, String id, String name) {
        access.lockAdministrator(actor);
        if (!ManagedOauthInput.validIdentifier(id) || RESERVED_RESOURCES.contains(id)) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_RESOURCE);
        }
        String resourceName = ManagedOauthInput.name(name);
        String clientId = "api_" + UUID.randomUUID();
        String value = ManagedClientCredentials.issueValue();
        try {
            jdbc.update("""
                    insert into jauth_api_resource (id, resource_name, introspection_client_id, introspection_secret_hash)
                    values (?, ?, ?, ?)
                    """, id, resourceName, clientId, credentials.hash(value));
        } catch (DuplicateKeyException duplicate) {
            throw new ClientRegistryException(ClientRegistryException.Reason.CONFLICT);
        }
        var secret = new ManagedClientCredentials.IssuedSecret(value, null);
        return new IssuedResource(new Resource(id, resourceName, clientId, true), secret);
    }

    @Transactional(rollbackFor = Exception.class)
    public Scope createScope(String actor, String id, String resourceId, String name, String description) {
        access.lockAdministrator(actor);
        if (!ManagedOauthInput.validIdentifier(id) || EXAMPLE_SCOPE.equals(id)) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_SCOPE);
        }
        Resource resource = requireEnabledResource(resourceId);
        if (resource.introspectionClientId() == null) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_RESOURCE);
        }
        String displayName = ManagedOauthInput.name(name);
        String detail = ManagedOauthInput.description(description);
        try {
            jdbc.update("""
                    insert into jauth_oauth_scope (scope_id, resource_id, display_name, description)
                    values (?, ?, ?, ?)
                    """, id, resourceId, displayName, detail);
        } catch (DuplicateKeyException duplicate) {
            throw new ClientRegistryException(ClientRegistryException.Reason.CONFLICT);
        }
        return new Scope(id, resourceId, displayName, detail, true, 0);
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean setScopeEnabled(String actor, String id, boolean enabled) {
        access.lockAdministrator(actor);
        return jdbc.update("""
                update jauth_oauth_scope set enabled = ?, security_version = security_version + 1
                where scope_id = ? and enabled <> ?
                """, enabled, id, enabled) > 0;
    }

    Resource requireEnabledResource(String id) {
        return byId(id).filter(Resource::enabled)
                .orElseThrow(() -> new ClientRegistryException(ClientRegistryException.Reason.INVALID_RESOURCE));
    }

    private static Resource readResource(ResultSet row, int index) throws SQLException {
        return new Resource(
                row.getString("id"),
                row.getString("resource_name"),
                row.getString("introspection_client_id"),
                row.getBoolean("enabled"));
    }

    private static Scope readScope(ResultSet row, int index) throws SQLException {
        return new Scope(
                row.getString("scope_id"),
                row.getString("resource_id"),
                row.getString("display_name"),
                row.getString("description"),
                row.getBoolean("enabled"),
                row.getLong("security_version"));
    }

    record Resource(String id, String name, String introspectionClientId, boolean enabled) {}

    record Scope(
            String id, String resourceId, String name, String description, boolean enabled, long securityVersion) {}

    record IssuedResource(Resource resource, ManagedClientCredentials.IssuedSecret secret) {}
}
