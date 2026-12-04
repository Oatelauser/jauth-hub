package io.github.oatelauser.jauthhub;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

final class TokenFamilies {

    private final JdbcTemplate jdbc;
    private final Duration absoluteLifetime;
    private final HostAccountAuthority hostAccounts;

    TokenFamilies(JdbcTemplate jdbc, TokenLifetimePolicy policy, HostAccountAuthority hostAccounts) {
        this.jdbc = jdbc;
        this.absoluteLifetime = policy.refreshAbsolute();
        this.hostAccounts = hostAccounts;
    }

    /** Grant writers and user-wide revocation acquire the account lock before modifying grants. */
    boolean lockAccount(String accountId) {
        return jdbc.queryForList(
                        "select enabled from jauth_local_account where id = ? for update", Boolean.class, accountId)
                .contains(Boolean.TRUE);
    }

    Optional<RefreshReference> locateRefresh(String digest) {
        return jdbc
                .query(
                        """
                        select id, principal_name, registered_client_id, false as spent
                        from oauth2_authorization where refresh_token_value = ?
                        union all
                        select a.id, a.principal_name, a.registered_client_id, true as spent
                        from jauth_spent_refresh s join oauth2_authorization a on a.id = s.authorization_id
                        where s.token_digest = ?
                        """,
                        (row, index) -> new RefreshReference(
                                row.getString("id"),
                                row.getString("principal_name"),
                                row.getString("registered_client_id"),
                                row.getBoolean("spent")),
                        digest,
                        digest)
                .stream()
                .findFirst();
    }

    boolean isEffective(OAuth2Authorization authorization, Instant now) {
        if (!hostAccounts.permits(authorization.getPrincipalName())) {
            return false;
        }
        return jdbc.queryForList("""
                        select u.security_version from oauth2_authorization a
                        join jauth_local_account u on u.id = a.principal_name
                        join oauth2_authorization family
                            on family.id = coalesce(a.jauth_parent_authorization_id, a.id)
                        where a.id = ? and u.enabled = true
                          and family.jauth_family_revoked_at is null
                          and (family.jauth_family_expires_at is null or family.jauth_family_expires_at > ?)
                        """, Long.class, authorization.getId(), now.atOffset(ZoneOffset.UTC)).stream()
                .anyMatch(version -> matchesGrantVersion(authorization, version));
    }

    private static boolean matchesGrantVersion(OAuth2Authorization authorization, long version) {
        Object saved = authorization.getAttribute(Principal.class.getName());
        return saved instanceof Authentication authentication
                && AccountSecurityVersion.matches(authentication.getDetails(), version);
    }

    Optional<Instant> deadline(String authorizationId) {
        return jdbc
                .query(
                        "select jauth_family_expires_at from oauth2_authorization where id = ?",
                        (row, index) -> row.getTimestamp(1),
                        authorizationId)
                .stream()
                .filter(timestamp -> timestamp != null)
                .findFirst()
                .map(java.sql.Timestamp::toInstant);
    }

    void start(String authorizationId, Instant issuedAt) {
        jdbc.update(
                "update oauth2_authorization set jauth_family_expires_at = ? where id = ?",
                issuedAt.plus(absoluteLifetime).atOffset(ZoneOffset.UTC),
                authorizationId);
    }

    void consume(String authorizationId, String digest) {
        jdbc.update(
                "insert into jauth_spent_refresh (token_digest, authorization_id) values (?, ?)",
                digest,
                authorizationId);
    }

    void revoke(String authorizationId, Instant now) {
        jdbc.update("""
                update oauth2_authorization set jauth_family_revoked_at = ?
                where id = ? and jauth_family_revoked_at is null
                """, now.atOffset(ZoneOffset.UTC), authorizationId);
    }

    void retainPreviousAccess(
            OAuth2Authorization previous, RegisteredClient client, OAuth2AuthorizationService authorizations) {
        var access = previous.getAccessToken();
        if (access == null || !access.isActive()) {
            return;
        }
        String id = UUID.randomUUID().toString();
        var archive = OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName(previous.getPrincipalName())
                .authorizationGrantType(previous.getAuthorizationGrantType())
                .authorizedScopes(access.getToken().getScopes())
                .attributes(attributes -> {
                    attributes.putAll(previous.getAttributes());
                    attributes.remove(OAuth2ParameterNames.STATE);
                })
                .token(access.getToken(), metadata -> metadata.putAll(access.getMetadata()));
        var idToken = previous.getToken(OidcIdToken.class);
        if (idToken != null) {
            addUserInfoClaims(archive, idToken, id);
        }
        authorizations.save(archive.build());
        jdbc.update(
                "update oauth2_authorization set jauth_parent_authorization_id = ? where id = ?", previous.getId(), id);
    }

    void clearExpiredAccess(String familyId, Instant now) {
        jdbc.update("""
                delete from oauth2_authorization
                where jauth_parent_authorization_id = ? and access_token_expires_at <= ?
                """, familyId, now.atOffset(ZoneOffset.UTC));
    }

    private static void addUserInfoClaims(
            OAuth2Authorization.Builder archive, OAuth2Authorization.Token<OidcIdToken> previous, String id) {
        var token = previous.getToken();
        // UserInfo needs the prior claims. A synthetic identifier avoids duplicating an ID-token hint.
        var claims = new OidcIdToken(id, token.getIssuedAt(), token.getExpiresAt(), token.getClaims());
        archive.token(claims, metadata -> metadata.putAll(previous.getMetadata()));
    }

    record RefreshReference(String authorizationId, String accountId, String clientId, boolean spent) {}
}
