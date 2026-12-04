package io.github.oatelauser.jauthhub;

import io.github.oatelauser.jauthhub.AccountDirectory.Account;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Verifies a host password against the bound account and its current security version.
 *
 * @author JAuth Hub contributors
 */
@Component
final class HostAccountPasswordProof {

    private static final Logger LOG = LoggerFactory.getLogger(HostAccountPasswordProof.class);
    private static final int MAX_PASSWORD_LENGTH = 256;

    private final JdbcTemplate jdbc;
    private final AccountDirectory accounts;
    private final HostAccountPasswordVerifier verifier;

    HostAccountPasswordProof(
            JdbcTemplate jdbc, AccountDirectory accounts, ObjectProvider<HostAccountPasswordVerifier> verifiers) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.verifier = verifiers.getIfAvailable();
    }

    boolean managed(String subject) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from jauth_local_account where id = ? and host_password_managed = true
                )
                """, Boolean.class, subject));
    }

    Optional<String> managedSubject(String username) {
        return jdbc.queryForList("""
                select id from jauth_local_account where username = ? and host_password_managed = true
                """, String.class, username).stream().findFirst();
    }

    Optional<Account> verify(String subject, String password) {
        var adapter = verifier;
        if (adapter == null || !validPassword(password)) {
            return Optional.empty();
        }
        var account = accounts.activeAccount(subject);
        if (account.isEmpty()) {
            return Optional.empty();
        }
        var snapshot = account.get();
        if (binding(snapshot).filter(bound -> matches(adapter, bound, password)).isEmpty()) {
            return Optional.empty();
        }
        // The host may have changed the password or revoked the account while verifying it.
        return accounts.activeAccount(subject).filter(snapshot::equals);
    }

    private Optional<Binding> binding(Account account) {
        return jdbc
                .query(
                        """
                        select h.host_account_id, h.host_revision
                        from jauth_host_account h
                        join jauth_local_account a on a.id = h.local_account_id
                        where a.id = ? and a.security_version = ? and a.enabled = true
                            and a.host_password_managed = true and h.host_enabled = true
                        """,
                        (row, index) -> new Binding(row.getString("host_account_id"), row.getLong("host_revision")),
                        account.id(),
                        account.version())
                .stream()
                .findFirst();
    }

    private static boolean validPassword(String password) {
        return password != null && !password.isEmpty() && password.length() <= MAX_PASSWORD_LENGTH;
    }

    private static boolean matches(HostAccountPasswordVerifier adapter, Binding binding, String password) {
        try {
            var proof = Objects.requireNonNull(adapter.verify(binding.hostAccountId(), password));
            return proof.isPresent() && proof.getAsLong() == binding.revision();
        } catch (RuntimeException unavailable) {
            // Adapter exceptions can contain credential-store details.
            LOG.warn("Unable to verify a host account password");
            return false;
        }
    }

    private record Binding(String hostAccountId, long revision) {}
}
