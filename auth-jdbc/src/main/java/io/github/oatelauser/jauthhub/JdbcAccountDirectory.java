package io.github.oatelauser.jauthhub;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class JdbcAccountDirectory implements AccountDirectory {

    private final JdbcTemplate jdbc;
    private final HostAccountAuthority hostAccounts;

    JdbcAccountDirectory(JdbcTemplate jdbc, HostAccountAuthority hostAccounts) {
        this.jdbc = jdbc;
        this.hostAccounts = hostAccounts;
    }

    @Override
    public Optional<Account> activeAccount(String id) {
        if (!hostAccounts.permits(id)) {
            return Optional.empty();
        }
        return jdbc
                .query(
                        """
                select username, is_admin, security_version from jauth_local_account
                where id = ? and enabled = true
                """,
                        (row, index) -> new Account(
                                id,
                                row.getString("username"),
                                row.getBoolean("is_admin"),
                                row.getLong("security_version")),
                        id)
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PasswordCredential> passwordCredential(String username) {
        return jdbc
                .queryForList(
                        "select id from jauth_local_account where username = ? and password_hash is not null",
                        String.class,
                        username)
                .stream()
                .findFirst()
                .filter(hostAccounts::permits)
                .flatMap(id -> readPasswordCredential(id, username));
    }

    private Optional<PasswordCredential> readPasswordCredential(String id, String username) {
        // Host reconciliation may advance the security version before the password proof starts.
        return jdbc
                .query(
                        """
                select password_hash, enabled, security_version
                from jauth_local_account
                where id = ? and username = ? and password_hash is not null
                """,
                        (row, index) -> new PasswordCredential(
                                id,
                                row.getString("password_hash"),
                                row.getBoolean("enabled"),
                                row.getLong("security_version")),
                        id,
                        username)
                .stream()
                .findFirst();
    }
}
