package io.github.oatelauser.jauthhub;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class AccountIdentityUnlink {

    private final JdbcTemplate jdbc;
    private final UpstreamCatalog providers;
    private final AccountAccessRevocation revocation;

    AccountIdentityUnlink(JdbcTemplate jdbc, UpstreamCatalog providers, AccountAccessRevocation revocation) {
        this.jdbc = jdbc;
        this.providers = providers;
        this.revocation = revocation;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome remove(Authentication authentication, String provider) {
        String accountId = authentication.getName();
        var account = lockAccount(accountId);
        if (account == null || !BrowserAccountSessions.matchesVersion(authentication.getDetails(), account.version())) {
            return Outcome.INVALID;
        }
        var bound = jdbc.queryForList("""
                select provider_id from jauth_upstream_identity where local_account_id = ? order by provider_id
                """, String.class, accountId);
        if (!bound.contains(provider)) {
            return Outcome.INVALID;
        }
        if (!account.localPassword()
                && bound.stream().filter(id -> !id.equals(provider)).noneMatch(this::lockAvailable)) {
            return Outcome.LAST_METHOD;
        }
        jdbc.update(
                "delete from jauth_upstream_identity where local_account_id = ? and provider_id = ?",
                accountId,
                provider);
        revocation.revokeLocked(accountId);
        jdbc.update("""
                insert into jauth_security_audit (event_id, event_type, actor_account_id, target_account_id, provider_id)
                values (?, 'account.identity_unlinked', ?, ?, ?)
                """, UUID.randomUUID().toString(), accountId, accountId, provider);
        return Outcome.REMOVED;
    }

    private AccountState lockAccount(String accountId) {
        return jdbc
                .query(
                        """
                select password_hash is not null as local_password, security_version
                from jauth_local_account where id = ? and enabled = true for update
                """,
                        (row, index) ->
                                new AccountState(row.getBoolean("local_password"), row.getLong("security_version")),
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

    private record AccountState(boolean localPassword, long version) {}

    enum Outcome {
        /** The link was removed and account access was revoked. */
        REMOVED,
        /** Removing the link would leave no usable sign-in method. */
        LAST_METHOD,
        /** No current session or matching binding exists. */
        INVALID
    }
}
