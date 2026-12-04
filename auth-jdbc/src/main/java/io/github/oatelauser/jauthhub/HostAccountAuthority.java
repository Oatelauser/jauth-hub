package io.github.oatelauser.jauthhub;

import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Reconciles host revocation with the existing local account lock and security version.
 *
 * @author JAuth Hub contributors
 */
@Component
final class HostAccountAuthority {

    private static final Logger LOG = LoggerFactory.getLogger(HostAccountAuthority.class);
    private static final int HOST_ID_LIMIT = 128;

    private final JdbcTemplate jdbc;
    private final AccountAccessRevocation revocation;
    private final TransactionTemplate transactions;
    private final HostAccountStateSource source;

    HostAccountAuthority(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            AccountAccessRevocation revocation,
            ObjectProvider<HostAccountStateSource> sources) {
        this.jdbc = jdbc;
        this.revocation = revocation;
        this.transactions = new TransactionTemplate(transactionManager);
        this.source = sources.getIfAvailable();
    }

    boolean permits(String subject) {
        if (binding(subject).isEmpty()) {
            return true;
        }
        if (source == null) {
            return false;
        }
        return Boolean.TRUE.equals(transactions.execute(status -> refreshLocked(subject, source)));
    }

    void bind(String subject, String hostAccountId) {
        if (!StringUtils.hasText(subject) || !validHostAccountId(hostAccountId)) {
            throw new IllegalArgumentException("A local subject and a stable host account ID are required");
        }
        var directory = requireSource();
        transactions.executeWithoutResult(status -> bindLocked(subject, hostAccountId, directory));
    }

    static boolean validHostAccountId(String hostAccountId) {
        return StringUtils.hasText(hostAccountId) && hostAccountId.length() <= HOST_ID_LIMIT;
    }

    void bindProvisioned(String subject, String hostAccountId) {
        var state = lookup(requireSource(), hostAccountId);
        if (!state.enabled()) {
            throw new IllegalArgumentException("The host account is disabled");
        }
        // Provisioning owns the new account row and commits its first binding in the same transaction.
        insertBinding(subject, hostAccountId, state);
    }

    private HostAccountStateSource requireSource() {
        var directory = source;
        if (directory == null) {
            throw new IllegalStateException("No host account state source is configured");
        }
        return directory;
    }

    private void bindLocked(String subject, String hostAccountId, HostAccountStateSource directory) {
        if (!lockAccount(subject)) {
            throw new IllegalArgumentException("The local account does not exist or has been deleted");
        }
        var existing = binding(subject);
        if (existing.isPresent()) {
            if (!existing.get().hostAccountId().equals(hostAccountId)) {
                throw new IllegalStateException("The local account already has a host identity");
            }
            return;
        }
        insertBinding(subject, hostAccountId, lookup(directory, hostAccountId));
        revocation.revokeLocked(subject);
    }

    private static HostAccountStateSource.State lookup(HostAccountStateSource directory, String hostAccountId) {
        return directory
                .lookup(hostAccountId)
                .orElseThrow(() -> new IllegalArgumentException("The host account does not exist"));
    }

    private void insertBinding(String subject, String hostAccountId, HostAccountStateSource.State state) {
        jdbc.update("""
                insert into jauth_host_account (local_account_id, host_account_id, host_revision, host_enabled)
                values (?, ?, ?, ?)
                """, subject, hostAccountId, state.revision(), state.enabled());
    }

    private boolean refreshLocked(String subject, HostAccountStateSource directory) {
        if (!lockAccount(subject)) {
            return false;
        }
        var bound = binding(subject).orElseThrow();
        Optional<HostAccountStateSource.State> lookup;
        try {
            lookup = Objects.requireNonNull(directory.lookup(bound.hostAccountId()));
        } catch (RuntimeException unavailable) {
            // Adapter messages may reveal connection details. An outage does not change the recorded revision.
            LOG.warn("Unable to read host account state");
            return false;
        }
        var observed = lookup.orElseGet(() -> new HostAccountStateSource.State(false, bound.revision()));
        return reconcile(subject, bound, observed);
    }

    private boolean reconcile(String subject, Binding bound, HostAccountStateSource.State observed) {
        if (observed.revision() < bound.revision()) {
            return false;
        }
        boolean sameRevision = observed.revision() == bound.revision();
        boolean newlyDisabled = bound.enabled() && !observed.enabled();
        if (sameRevision && !newlyDisabled) {
            // Once a missing or disabled account is observed, the same revision cannot restore access.
            return observed.enabled() && bound.enabled();
        }
        jdbc.update("""
                update jauth_host_account set host_revision = ?, host_enabled = ? where local_account_id = ?
                """, observed.revision(), observed.enabled(), subject);
        revocation.revokeLocked(subject);
        return observed.enabled();
    }

    private boolean lockAccount(String subject) {
        return !jdbc.queryForList(
                        "select id from jauth_local_account where id = ? and deleted_at is null for update",
                        String.class,
                        subject)
                .isEmpty();
    }

    private Optional<Binding> binding(String subject) {
        return jdbc
                .query(
                        """
                        select host_account_id, host_revision, host_enabled
                        from jauth_host_account where local_account_id = ?
                        """,
                        (row, index) -> new Binding(
                                row.getString("host_account_id"),
                                row.getLong("host_revision"),
                                row.getBoolean("host_enabled")),
                        subject)
                .stream()
                .findFirst();
    }

    private record Binding(String hostAccountId, long revision, boolean enabled) {}
}
