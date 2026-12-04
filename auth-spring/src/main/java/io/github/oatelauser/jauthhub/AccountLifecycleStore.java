package io.github.oatelauser.jauthhub;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class AccountLifecycleStore {

    private static final int LOOKUP_LIMIT = 50;
    /** Keeps the retired account row while freeing its former login name. */
    private static final String TOMBSTONE_PREFIX = "~deleted:";

    private static final String ACCOUNT_ROWS = """
            select a.id, case when a.deleted_at is null then a.username end as username,
                a.verified_email, a.enabled, a.is_admin, a.is_developer, a.security_version,
                a.password_hash is not null as local_password,
                exists (select 1 from jauth_mfa_credential m where m.account_id = a.id) as mfa_enrolled,
                a.deletion_requested_at, a.deletion_started_at, a.deleted_at,
                case
                    when a.deleted_at is not null then 'COMPLETED'
                    when a.deletion_started_at is not null then 'PROCESSING'
                    when a.deletion_requested_at is not null then 'REQUESTED'
                    else 'NONE'
                end as deletion_state
            from jauth_local_account a
            """;

    private final JdbcTemplate jdbc;
    private final AccountAccessRevocation revocation;
    private final SecurityAudit audit;

    AccountLifecycleStore(JdbcTemplate jdbc, AccountAccessRevocation revocation, SecurityAudit audit) {
        this.jdbc = jdbc;
        this.revocation = revocation;
        this.audit = audit;
    }

    List<AccountLifecycle.AccountView> lookup(String query, AccountLifecycle.DeletionState filter) {
        String requestedState = filter == null ? "" : filter.name();
        boolean showCompleted = filter == AccountLifecycle.DeletionState.COMPLETED && query.isEmpty();
        return jdbc
                .query(
                        "select result.* from (" + ACCOUNT_ROWS + ") result " + """
                where (? = '' or result.deletion_state = ?)
                    and (result.id = ? or position(lower(?) in lower(result.username)) > 0
                        or (? and result.deletion_state = 'COMPLETED'))
                order by case result.deletion_state when 'PROCESSING' then 0 when 'REQUESTED' then 1 else 2 end,
                    coalesce(result.deleted_at, result.deletion_started_at, result.deletion_requested_at)
                        desc nulls last,
                    result.username, result.id
                limit ?
                """,
                        AccountLifecycleStore::readAccount,
                        requestedState,
                        requestedState,
                        query,
                        query,
                        showCompleted,
                        LOOKUP_LIMIT)
                .stream()
                .map(AccountRecord::view)
                .toList();
    }

    Optional<AccountRecord> account(String id) {
        return jdbc.query(ACCOUNT_ROWS + "where a.id = ?", AccountLifecycleStore::readAccount, id).stream()
                .findFirst();
    }

    void lockAdminControl() {
        // This row serializes admin state changes and deployment emergency recovery across nodes.
        jdbc.queryForObject(
                "select marker_id from jauth_admin_bootstrap where marker_id = 1 for update", Integer.class);
    }

    List<AccountRecord> lockAccounts(String actor, String target, String recipient) {
        return jdbc.query(
                ACCOUNT_ROWS + "where a.id in (?, ?, ?) order by a.id for update",
                AccountLifecycleStore::readAccount,
                actor,
                target,
                recipient);
    }

    List<AccountLifecycle.OwnedApplication> applications(String ownerId) {
        return jdbc.query(
                """
                select id, client_id, client_name, enabled, client_kind from jauth_oauth_client
                where owner_id = ? order by client_name, id
                """,
                (row, index) -> new AccountLifecycle.OwnedApplication(
                        row.getString("id"),
                        row.getString("client_id"),
                        row.getString("client_name"),
                        row.getBoolean("enabled"),
                        ManagedClientStore.Kind.valueOf(row.getString("client_kind"))),
                ownerId);
    }

    boolean lockOwnedApplication(String ownerId, String appId) {
        return !jdbc.queryForList("""
                select id from jauth_oauth_client where owner_id = ? and id = ? for update
                """, String.class, ownerId, appId).isEmpty();
    }

    boolean hasOtherActiveAdmin(String target) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from jauth_local_account where enabled = true and is_admin = true and id <> ?)
                """, Boolean.class, target));
    }

    boolean hasOwnedApplications(String ownerId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from jauth_oauth_client where owner_id = ?)
                """, Boolean.class, ownerId));
    }

    void requestDeletion(String accountId) {
        jdbc.update("update jauth_local_account set deletion_requested_at = current_timestamp where id = ?", accountId);
    }

    void setEnabled(String accountId, boolean enabled) {
        jdbc.update("update jauth_local_account set enabled = ? where id = ?", enabled, accountId);
        if (!enabled) {
            revokeLocked(accountId);
        }
    }

    void beginDeletion(String accountId) {
        jdbc.update("""
                update jauth_local_account set enabled = false, deletion_started_at = current_timestamp where id = ?
                """, accountId);
        revokeLocked(accountId);
    }

    void transferApplication(String appId, String recipient) {
        // The former owner may still know the issued secrets, so the recipient must restore service explicitly.
        jdbc.update("""
                update jauth_oauth_client set owner_id = ?, enabled = false, security_version = security_version + 1
                where id = ?
                """, recipient, appId);
        jdbc.update("delete from jauth_oauth_client_credential where client_id = ?", appId);
        revokeApplicationLocked(appId);
    }

    void disposeApplication(String appId) {
        revokeApplicationLocked(appId);
        jdbc.update("delete from oauth2_authorization_consent where registered_client_id = ?", appId);
        // Redirects, scope membership and client secrets belong to the registry row and cascade.
        jdbc.update("delete from jauth_oauth_client where id = ?", appId);
    }

    void completeDeletion(AccountLifecycle.AccountView account) {
        String id = account.id();
        revokeLocked(id);
        purgePersonalRecords(account);
        jdbc.update("""
                update jauth_local_account
                set username = ?, password_hash = null, verified_email = null, is_admin = false, is_developer = false,
                    deleted_at = current_timestamp
                where id = ?
                """, TOMBSTONE_PREFIX + id, id);
    }

    void audit(String event, String actor, String target, String clientId) {
        audit.record(event, actor, target, clientId, null);
    }

    private void revokeLocked(String accountId) {
        jdbc.update("delete from jauth_password_reset where account_id = ?", accountId);
        revocation.revokeLocked(accountId);
    }

    private void revokeApplicationLocked(String appId) {
        jdbc.update("delete from oauth2_authorization where registered_client_id = ?", appId);
    }

    private void purgePersonalRecords(AccountLifecycle.AccountView account) {
        String id = account.id();
        jdbc.update("delete from jauth_host_account where local_account_id = ?", id);
        jdbc.update("delete from jauth_upstream_identity where local_account_id = ?", id);
        jdbc.update("delete from jauth_mfa_credential where account_id = ?", id);
        jdbc.update("delete from jauth_mfa_attempt where account_id = ?", id);
        jdbc.update("delete from oauth2_authorization_consent where principal_name = ?", id);
        jdbc.update("delete from spring_session where principal_name = ?", id);
        jdbc.update(
                "delete from jauth_registration_pending where username = ? or email = ?",
                account.username(),
                account.verifiedEmail());
        jdbc.update(
                "delete from jauth_external_signup_pending where username = ? or email = ?",
                account.username(),
                account.verifiedEmail());
        jdbc.update("delete from jauth_registration_mail_cooldown where email = ?", account.verifiedEmail());
    }

    private static AccountRecord readAccount(ResultSet row, int index) throws SQLException {
        var requested = row.getObject("deletion_requested_at", OffsetDateTime.class);
        var started = row.getObject("deletion_started_at", OffsetDateTime.class);
        var deleted = row.getObject("deleted_at", OffsetDateTime.class);
        var view = new AccountLifecycle.AccountView(
                row.getString("id"),
                row.getString("username"),
                row.getString("verified_email"),
                row.getBoolean("enabled"),
                row.getBoolean("is_admin"),
                row.getBoolean("is_developer"),
                row.getBoolean("local_password"),
                row.getBoolean("mfa_enrolled"),
                AccountLifecycle.DeletionState.valueOf(row.getString("deletion_state")),
                requested,
                started,
                deleted);
        return new AccountRecord(view, row.getLong("security_version"));
    }

    record AccountRecord(AccountLifecycle.AccountView view, long version) {}
}
