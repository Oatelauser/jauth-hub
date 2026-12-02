package io.github.oatelauser.jauthhub;

import jakarta.annotation.PostConstruct;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class ManagedClientStore {

    private static final int MAX_REDIRECTS = 20;
    private static final int MAX_SCOPE_TEXT = 1000;
    private static final String SCOPE_SEPARATOR = " ";
    private static final String OPENID = "openid";
    private static final String CLIENT_HEADER = """
            select id, client_id, owner_id, client_name, client_kind, resource_id, enabled, security_version
            from jauth_oauth_client
            """;

    private final JdbcTemplate jdbc;
    private final DeveloperAccess access;
    private final ResourceScopeCatalog catalog;
    private final ManagedClientCredentials credentials;
    private final boolean allowLoopback;
    private final int ownerQuota;

    ManagedClientStore(
            JdbcTemplate jdbc,
            DeveloperAccess access,
            ResourceScopeCatalog catalog,
            ManagedClientCredentials credentials,
            AuthServerProperties properties,
            @Value("${jauth.developer.app-quota:20}") int ownerQuota) {
        this.jdbc = jdbc;
        this.access = access;
        this.catalog = catalog;
        this.credentials = credentials;
        this.allowLoopback = !properties.usesHttps();
        this.ownerQuota = ownerQuota;
    }

    @PostConstruct
    void validateQuota() {
        if (ownerQuota < 1) {
            throw new IllegalArgumentException("Client quota must be positive");
        }
    }

    Optional<ManagedClient> byId(String id) {
        return jdbc.query(CLIENT_HEADER + "where id = ?", ManagedClientStore::readHeader, id).stream()
                .findFirst()
                .map(this::materialize);
    }

    Optional<ManagedClient> byClientId(String clientId) {
        return jdbc.query(CLIENT_HEADER + "where client_id = ?", ManagedClientStore::readHeader, clientId).stream()
                .findFirst()
                .map(this::materialize);
    }

    Optional<ManagedClient> owned(String actor, String id) {
        access.requireManagement(actor);
        return jdbc
                .query(CLIENT_HEADER + "where id = ? and owner_id = ?", ManagedClientStore::readHeader, id, actor)
                .stream()
                .findFirst()
                .map(this::materialize);
    }

    List<ManagedClient> listOwned(String actor) {
        access.requireManagement(actor);
        var headers = jdbc.query(
                CLIENT_HEADER + "where owner_id = ? order by client_name, id", ManagedClientStore::readHeader, actor);
        if (headers.isEmpty()) {
            return List.of();
        }
        var assignedRedirects = memberships("""
                select client.id, redirect.redirect_uri from jauth_oauth_client client
                join jauth_oauth_redirect redirect on redirect.client_id = client.id
                where client.owner_id = ?
                """, actor);
        var assignedScopes = memberships("""
                select client.id, scope.scope_id from jauth_oauth_client client
                join jauth_oauth_client_scope scope on scope.client_id = client.id
                where client.owner_id = ?
                """, actor);
        return headers.stream()
                .map(header -> header.withMembership(
                        assignedRedirects.getOrDefault(header.id(), Set.of()),
                        assignedScopes.getOrDefault(header.id(), Set.of())))
                .toList();
    }

    List<String> activeCredentialHashes(String id) {
        return credentials.activeHashes(id);
    }

    Optional<Long> lockActiveVersion(String id) {
        return jdbc.queryForList("""
                select security_version from jauth_oauth_client where id = ? and enabled = true for update
                """, Long.class, id).stream().findFirst();
    }

    ManagedClientCredentials.CredentialStatus credentialStatus(String actor, String id) {
        owned(actor, id).orElseThrow(ManagedClientStore::notFound);
        return credentials.status(id);
    }

    @Transactional(rollbackFor = Exception.class)
    public IssuedClient create(String actor, ClientDraft draft) {
        access.lockManager(actor);
        enforceOwnerQuota(actor);
        if (draft == null || draft.kind() == null) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_RESOURCE);
        }
        var details = validate(draft.name(), draft.resourceId(), draft.redirectUris(), draft.scopes());
        String id = UUID.randomUUID().toString();
        String clientId = "app_" + id;
        jdbc.update("""
                insert into jauth_oauth_client (id, client_id, owner_id, client_name, client_kind, resource_id)
                values (?, ?, ?, ?, ?, ?)
                """, id, clientId, actor, details.name(), draft.kind().name(), draft.resourceId());
        writeMembership(id, details);
        var client = new ManagedClient(
                id,
                clientId,
                actor,
                details.name(),
                draft.kind(),
                draft.resourceId(),
                true,
                0,
                details.redirectUris(),
                details.scopes());
        var secret = draft.kind() == Kind.CONFIDENTIAL ? credentials.initialize(id) : null;
        return new IssuedClient(client, secret);
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClient update(String actor, String id, ClientUpdate update) {
        Header header = lockOwned(actor, id);
        if (update == null) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_NAME);
        }
        var details = validate(update.name(), header.resourceId(), update.redirectUris(), update.scopes());
        long version = header.securityVersion();
        if (!details.scopes().containsAll(scopes(id)) || !details.redirectUris().containsAll(redirects(id))) {
            version++;
        }
        jdbc.update(
                "update jauth_oauth_client set client_name = ?, security_version = ? where id = ?",
                details.name(),
                version,
                id);
        jdbc.update("delete from jauth_oauth_redirect where client_id = ?", id);
        jdbc.update("delete from jauth_oauth_client_scope where client_id = ?", id);
        writeMembership(id, details);
        return new ManagedClient(
                id,
                header.clientId(),
                actor,
                details.name(),
                header.kind(),
                header.resourceId(),
                header.enabled(),
                version,
                details.redirectUris(),
                details.scopes());
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean setEnabled(String actor, String id, boolean enabled) {
        lockManageable(actor, id);
        return jdbc.update("""
                update jauth_oauth_client set enabled = ?, security_version = security_version + 1
                where id = ? and enabled <> ?
                """, enabled, id, enabled) > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientCredentials.IssuedSecret rotateSecret(String actor, String id) {
        Header client = lockOwned(actor, id);
        if (client.kind() != Kind.CONFIDENTIAL || !client.enabled()) {
            throw new ClientRegistryException(ClientRegistryException.Reason.SECRET_UNAVAILABLE);
        }
        return credentials.rotate(id);
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientCredentials.IssuedSecret replaceSecret(String actor, String id) {
        Header client = lockManageable(actor, id);
        if (client.kind() != Kind.CONFIDENTIAL) {
            throw new ClientRegistryException(ClientRegistryException.Reason.SECRET_UNAVAILABLE);
        }
        // The caller can invalidate outstanding grants in this same transaction before restoring service.
        jdbc.update(
                "update jauth_oauth_client set enabled = false, security_version = security_version + 1 where id = ?",
                id);
        return credentials.replace(id);
    }

    private void enforceOwnerQuota(String actor) {
        Integer count =
                jdbc.queryForObject("select count(*) from jauth_oauth_client where owner_id = ?", Integer.class, actor);
        if (count != null && count >= ownerQuota) {
            throw new ClientRegistryException(ClientRegistryException.Reason.QUOTA_EXCEEDED);
        }
    }

    private Header lockOwned(String actor, String id) {
        access.lockManager(actor);
        return lockClientForOwner(actor, id);
    }

    private Header lockManageable(String actor, String id) {
        var manager = access.lockManager(actor);
        return manager.admin() ? lockClient(id) : lockClientForOwner(actor, id);
    }

    private Header lockClientForOwner(String actor, String id) {
        return jdbc
                .query(
                        CLIENT_HEADER + "where id = ? and owner_id = ? for update",
                        ManagedClientStore::readHeader,
                        id,
                        actor)
                .stream()
                .findFirst()
                .orElseThrow(ManagedClientStore::notFound);
    }

    private Header lockClient(String id) {
        return jdbc.query(CLIENT_HEADER + "where id = ? for update", ManagedClientStore::readHeader, id).stream()
                .findFirst()
                .orElseThrow(ManagedClientStore::notFound);
    }

    private ClientUpdate validate(String name, String resourceId, Set<String> redirects, Set<String> scopes) {
        String label = ManagedOauthInput.name(name);
        catalog.requireEnabledResource(resourceId);
        if (redirects == null || redirects.isEmpty() || redirects.size() > MAX_REDIRECTS) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_REDIRECTS);
        }
        redirects.forEach(uri -> ManagedOauthInput.checkRedirect(uri, allowLoopback));
        validateScopes(resourceId, scopes);
        return new ClientUpdate(label, Set.copyOf(redirects), Set.copyOf(scopes));
    }

    private void validateScopes(String resourceId, Set<String> scopes) {
        if (scopes == null
                || scopes.isEmpty()
                || scopes.stream().anyMatch(id -> !ManagedOauthInput.validIdentifier(id))) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_SCOPES);
        }
        if (ResourceScopeCatalog.USERINFO.equals(resourceId) && !scopes.contains(OPENID)) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_SCOPES);
        }
        var allowed = catalog.scopes(resourceId).stream()
                .map(ResourceScopeCatalog.Scope::id)
                .collect(Collectors.toSet());
        if (!allowed.containsAll(scopes) || String.join(SCOPE_SEPARATOR, scopes).length() > MAX_SCOPE_TEXT) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_SCOPES);
        }
    }

    private void writeMembership(String id, ClientUpdate details) {
        jdbc.batchUpdate(
                "insert into jauth_oauth_redirect (client_id, redirect_uri, browser_origin) values (?, ?, ?)",
                details.redirectUris().stream()
                        .map(uri -> new Object[] {id, uri, PublicEndpointCors.originOfRedirect(uri)})
                        .toList());
        jdbc.batchUpdate(
                "insert into jauth_oauth_client_scope (client_id, scope_id) values (?, ?)",
                details.scopes().stream().map(scope -> new Object[] {id, scope}).toList());
    }

    private ManagedClient materialize(Header header) {
        return header.withMembership(redirects(header.id()), scopes(header.id()));
    }

    private Map<String, Set<String>> memberships(String sql, String ownerId) {
        return jdbc.query(sql, (row, index) -> new Membership(row.getString(1), row.getString(2)), ownerId).stream()
                .collect(Collectors.groupingBy(
                        Membership::clientId, Collectors.mapping(Membership::value, Collectors.toUnmodifiableSet())));
    }

    private Set<String> redirects(String id) {
        return Set.copyOf(jdbc.queryForList(
                "select redirect_uri from jauth_oauth_redirect where client_id = ?", String.class, id));
    }

    private Set<String> scopes(String id) {
        return Set.copyOf(jdbc.queryForList(
                "select scope_id from jauth_oauth_client_scope where client_id = ?", String.class, id));
    }

    private static Header readHeader(ResultSet row, int index) throws SQLException {
        return new Header(
                row.getString("id"),
                row.getString("client_id"),
                row.getString("owner_id"),
                row.getString("client_name"),
                Kind.valueOf(row.getString("client_kind")),
                row.getString("resource_id"),
                row.getBoolean("enabled"),
                row.getLong("security_version"));
    }

    private static ClientRegistryException notFound() {
        return new ClientRegistryException(ClientRegistryException.Reason.NOT_FOUND);
    }

    enum Kind {
        /** Browser-held credentials cannot authenticate the client with a shared secret. */
        PUBLIC,
        /** A server-side client authenticates with its own secret. */
        CONFIDENTIAL
    }

    record ClientDraft(String name, Kind kind, String resourceId, Set<String> redirectUris, Set<String> scopes) {}

    record ClientUpdate(String name, Set<String> redirectUris, Set<String> scopes) {}

    record ManagedClient(
            String id,
            String clientId,
            String ownerId,
            String name,
            Kind kind,
            String resourceId,
            boolean enabled,
            long securityVersion,
            Set<String> redirectUris,
            Set<String> scopes) {}

    record IssuedClient(ManagedClient client, ManagedClientCredentials.IssuedSecret secret) {}

    private record Header(
            String id,
            String clientId,
            String ownerId,
            String name,
            Kind kind,
            String resourceId,
            boolean enabled,
            long securityVersion) {

        ManagedClient withMembership(Set<String> redirects, Set<String> scopes) {
            return new ManagedClient(
                    id, clientId, ownerId, name, kind, resourceId, enabled, securityVersion, redirects, scopes);
        }
    }

    private record Membership(String clientId, String value) {}
}
