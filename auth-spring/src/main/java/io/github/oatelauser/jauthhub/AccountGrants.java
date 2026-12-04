package io.github.oatelauser.jauthhub;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Component
class AccountGrants {

    private static final int CLIENT_ID_MAX_LENGTH = 100;
    private static final String SCOPE_AUTHORITY_PREFIX = "SCOPE_";
    private static final Duration ACTIVITY_INTERVAL = Duration.ofMinutes(1);
    private final JdbcTemplate jdbc;
    private final RegisteredClientRepository clients;
    private final AuthorizationAccountGuard guard;
    private final AccountAccessRevocation revocation;
    private final SecurityAudit audit;

    AccountGrants(
            JdbcTemplate jdbc,
            RegisteredClientRepository clients,
            AuthorizationAccountGuard guard,
            AccountAccessRevocation revocation,
            SecurityAudit audit) {
        this.jdbc = jdbc;
        this.clients = clients;
        this.guard = guard;
        this.revocation = revocation;
        this.audit = audit;
    }

    List<Application> list(String accountId) {
        return jdbc
                .query(
                        """
                        select registered_client_id, authorities, jauth_last_used_at from oauth2_authorization_consent
                        where principal_name = ? order by jauth_last_used_at desc nulls last, registered_client_id
                        """,
                        (row, index) -> new Usage(
                                row.getString("registered_client_id"),
                                row.getString("authorities"),
                                row.getObject("jauth_last_used_at", OffsetDateTime.class)),
                        accountId)
                .stream()
                .map(this::application)
                .toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean revokeApplication(Authentication authentication, String clientId) {
        if (!StringUtils.hasText(clientId)
                || clientId.length() > CLIENT_ID_MAX_LENGTH
                || !guard.lockCurrent(authentication)) {
            return false;
        }
        String accountId = authentication.getName();
        int grants = jdbc.update(
                "delete from oauth2_authorization where principal_name = ? and registered_client_id = ?",
                accountId,
                clientId);
        int consent = jdbc.update(
                "delete from oauth2_authorization_consent where principal_name = ? and registered_client_id = ?",
                accountId,
                clientId);
        if (grants != 0 || consent != 0) {
            audit.record("app.revoked", accountId, accountId, clientId, null);
        }
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean revokeAllSessions(Authentication authentication) {
        if (!guard.lockCurrent(authentication)) {
            return false;
        }
        String accountId = authentication.getName();
        revocation.revokeLocked(accountId);
        audit.record("account.sessions_revoked", accountId, accountId);
        return true;
    }

    void recordUse(String clientId, String accountId) {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
                update oauth2_authorization_consent set jauth_last_used_at = ?
                where registered_client_id = ? and principal_name = ?
                and (jauth_last_used_at is null or jauth_last_used_at < ?)
                """, now, clientId, accountId, now.minus(ACTIVITY_INTERVAL));
    }

    private Application application(Usage usage) {
        var client = clients.findById(usage.id());
        // Retained consent stays visible and revocable even if the client is no longer active.
        var scopes = StringUtils.commaDelimitedListToSet(usage.authorities()).stream()
                .filter(authority -> authority.startsWith(SCOPE_AUTHORITY_PREFIX))
                .map(authority -> authority.substring(SCOPE_AUTHORITY_PREFIX.length()))
                .sorted()
                .toList();
        return new Application(
                usage.id(),
                client == null ? usage.id() : client.getClientId(),
                client == null ? usage.id() : client.getClientName(),
                scopes,
                usage.lastUsedAt());
    }

    record Application(String id, String clientId, String name, List<String> scopes, OffsetDateTime lastUsedAt) {}

    private record Usage(String id, String authorities, OffsetDateTime lastUsedAt) {}
}
