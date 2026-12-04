package io.github.oatelauser.jauthhub;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class AccountIdentityUnlink {

    private final JdbcTemplate jdbc;
    private final UpstreamCatalog providers;
    private final AccountAccessRevocation revocation;
    private final SecurityAudit audit;
    private final HostAccountPasswordProof hostPasswords;

    AccountIdentityUnlink(
            JdbcTemplate jdbc,
            UpstreamCatalog providers,
            AccountAccessRevocation revocation,
            SecurityAudit audit,
            HostAccountPasswordProof hostPasswords) {
        this.jdbc = jdbc;
        this.providers = providers;
        this.revocation = revocation;
        this.audit = audit;
        this.hostPasswords = hostPasswords;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome remove(Authentication authentication, String provider, String password) {
        String accountId = authentication.getName();
        var account = lockAccount(accountId);
        if (account == null || !AccountSecurityVersion.matches(authentication.getDetails(), account.version())) {
            return Outcome.INVALID;
        }
        var bound = jdbc.queryForList("""
                select provider_id from jauth_upstream_identity where local_account_id = ? order by provider_id
                """, String.class, accountId);
        if (!bound.contains(provider)) {
            return Outcome.INVALID;
        }
        boolean hasOtherSignIn = account.localPassword()
                || bound.stream().filter(id -> !id.equals(provider)).anyMatch(this::lockAvailable);
        if (!hasOtherSignIn) {
            var blocked = requireRemainingHostPassword(authentication, account, password);
            if (blocked != null) {
                return blocked;
            }
        }
        jdbc.update(
                "delete from jauth_upstream_identity where local_account_id = ? and provider_id = ?",
                accountId,
                provider);
        revocation.revokeLocked(accountId);
        audit.record("account.identity_unlinked", accountId, accountId, null, provider);
        return Outcome.REMOVED;
    }

    private Outcome requireRemainingHostPassword(Authentication authentication, AccountState account, String password) {
        if (!account.hostManagedPassword()) {
            return Outcome.LAST_METHOD;
        }
        var proof = hostPasswords.verify(authentication.getName(), password);
        if (proof.isEmpty()) {
            return Outcome.HOST_PASSWORD_REQUIRED;
        }
        // Verification may reconcile a new host revision after the initial session check.
        if (!AccountSecurityVersion.matches(
                authentication.getDetails(), proof.get().version())) {
            return Outcome.INVALID;
        }
        return null;
    }

    private AccountState lockAccount(String accountId) {
        return jdbc
                .query(
                        """
                select password_hash is not null as local_password, host_password_managed, security_version
                from jauth_local_account where id = ? and enabled = true for update
                """,
                        (row, index) -> new AccountState(
                                row.getBoolean("local_password"),
                                row.getBoolean("host_password_managed"),
                                row.getLong("security_version")),
                        accountId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private boolean lockAvailable(String provider) {
        var version = providers.availableVersion(provider);
        if (version.isEmpty()) {
            return false;
        }
        // Configuration writes take this row lock, so a remaining managed provider is usable at commit.
        return version.getAsLong() == 0
                || !jdbc.queryForList("""
                select provider_id from jauth_upstream_provider
                where provider_id = ? and configuration_version = ? and enabled = true for update
                """, String.class, provider, version.getAsLong())
                        .isEmpty();
    }

    private record AccountState(boolean localPassword, boolean hostManagedPassword, long version) {}

    enum Outcome {
        /** The link was removed and account access was revoked. */
        REMOVED,
        /** Removing the link would leave no usable sign-in method. */
        LAST_METHOD,
        /** The remaining host password needs a successful current proof. */
        HOST_PASSWORD_REQUIRED,
        /** No current session or matching binding exists. */
        INVALID
    }
}
