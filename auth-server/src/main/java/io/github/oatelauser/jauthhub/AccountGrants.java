package io.github.oatelauser.jauthhub;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Component
class AccountGrants {

    private static final int CLIENT_ID_MAX_LENGTH = 100;
    private static final Duration ACTIVITY_INTERVAL = Duration.ofMinutes(1);
    private final JdbcTemplate jdbc;
    private final RegisteredClientRepository clients;
    private final OAuth2AuthorizationConsentService consents;
    private final AuthorizationAccountGuard guard;

    AccountGrants(
            JdbcTemplate jdbc,
            RegisteredClientRepository clients,
            OAuth2AuthorizationConsentService consents,
            AuthorizationAccountGuard guard) {
        this.jdbc = jdbc;
        this.clients = clients;
        this.consents = consents;
        this.guard = guard;
    }

    List<Application> list(String accountId) {
        return jdbc
                .query(
                        """
                        select registered_client_id, jauth_last_used_at from oauth2_authorization_consent
                        where principal_name = ? order by jauth_last_used_at desc nulls last, registered_client_id
                        """,
                        (row, index) -> new Usage(
                                row.getString("registered_client_id"),
                                row.getObject("jauth_last_used_at", OffsetDateTime.class)),
                        accountId)
                .stream()
                .map(usage -> application(accountId, usage))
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
            audit("app.revoked", accountId, clientId);
        }
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean revokeAllSessions(Authentication authentication) {
        if (!guard.lockCurrent(authentication)) {
            return false;
        }
        String accountId = authentication.getName();
        jdbc.update("update jauth_local_account set security_version = security_version + 1 where id = ?", accountId);
        jdbc.update("delete from oauth2_authorization where principal_name = ?", accountId);
        audit("account.sessions_revoked", accountId, null);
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

    private Application application(String accountId, Usage usage) {
        var client = clients.findById(usage.id());
        var consent = consents.findById(usage.id(), accountId);
        var scopes = consent == null
                ? List.<String>of()
                : consent.getScopes().stream().sorted().toList();
        return new Application(
                usage.id(),
                client == null ? usage.id() : client.getClientId(),
                client == null ? usage.id() : client.getClientName(),
                scopes,
                usage.lastUsedAt());
    }

    private void audit(String event, String accountId, String clientId) {
        jdbc.update("""
                insert into jauth_security_audit
                    (event_id, event_type, actor_account_id, target_account_id, registered_client_id)
                values (?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString(), event, accountId, accountId, clientId);
    }

    record Application(String id, String clientId, String name, List<String> scopes, OffsetDateTime lastUsedAt) {}

    private record Usage(String id, OffsetDateTime lastUsedAt) {}
}
