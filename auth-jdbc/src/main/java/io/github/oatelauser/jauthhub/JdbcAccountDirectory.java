package io.github.oatelauser.jauthhub;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class JdbcAccountDirectory implements AccountDirectory {

    private final JdbcTemplate jdbc;

    JdbcAccountDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Account> activeAccount(String id) {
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
                .query(
                        """
                select id, password_hash, enabled, security_version
                from jauth_local_account
                where username = ? and password_hash is not null
                """,
                        (row, index) -> new PasswordCredential(
                                row.getString("id"),
                                row.getString("password_hash"),
                                row.getBoolean("enabled"),
                                row.getLong("security_version")),
                        username)
                .stream()
                .findFirst();
    }
}
