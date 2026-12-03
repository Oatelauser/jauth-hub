package io.github.oatelauser.jauthhub;

import java.util.Objects;
import java.util.Optional;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class SignupPolicy {

    static final String LOCAL_SETTING = "JAUTH_LOCAL_SIGNUP_ENABLED";
    static final String EXTERNAL_SETTING = "JAUTH_EXTERNAL_SIGNUP_ENABLED";
    private static final String READ_POLICY = """
            select local_enabled, external_enabled, policy_version from jauth_signup_policy where marker_id = 1
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final DeveloperAccess access;
    private final SecurityAudit audit;
    private final Optional<Boolean> localOverride;
    private final Optional<Boolean> externalOverride;

    SignupPolicy(
            JdbcTemplate jdbc,
            PlatformTransactionManager manager,
            DeveloperAccess access,
            SecurityAudit audit,
            Environment environment) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.access = access;
        this.audit = audit;
        this.localOverride = deploymentValue(environment, LOCAL_SETTING);
        this.externalOverride = deploymentValue(environment, EXTERNAL_SETTING);
    }

    Status status() {
        return view(read(false));
    }

    boolean enabled(Kind kind) {
        return override(kind).orElseGet(() -> read(false).enabled(kind));
    }

    /** Automatic account creation calls this inside the transaction that writes the account. */
    boolean lockEnabled(Kind kind) {
        return override(kind).orElseGet(() -> read(true).enabled(kind));
    }

    Status change(String administrator, Kind kind, boolean enabled, long version) {
        return Objects.requireNonNull(transactions.execute(status -> {
            access.lockAdministrator(administrator);
            var current = read(true);
            if (override(kind).isPresent() || current.version() != version) {
                throw new ClientRegistryException(ClientRegistryException.Reason.CONFLICT);
            }
            if (current.enabled(kind) == enabled) {
                return view(current);
            }
            var updated = new Stored(
                    kind == Kind.LOCAL ? enabled : current.local(),
                    kind == Kind.EXTERNAL ? enabled : current.external(),
                    version + 1);
            jdbc.update("""
                    update jauth_signup_policy set local_enabled = ?, external_enabled = ?, policy_version = ?
                    where marker_id = 1
                    """, updated.local(), updated.external(), updated.version());
            audit.record(kind.auditEvent(enabled), administrator, null);
            return view(updated);
        }));
    }

    private Status view(Stored stored) {
        return new Status(
                view(localOverride, stored.local()), view(externalOverride, stored.external()), stored.version());
    }

    private static Setting view(Optional<Boolean> deployment, boolean stored) {
        return deployment
                .map(value -> new Setting(value, "deployment"))
                .orElseGet(() -> new Setting(stored, "database"));
    }

    private Optional<Boolean> override(Kind kind) {
        return kind == Kind.LOCAL ? localOverride : externalOverride;
    }

    private static Optional<Boolean> deploymentValue(Environment environment, String key) {
        String raw = environment.getProperty(key);
        if (raw == null) {
            return Optional.empty();
        }
        if (raw.isBlank()) {
            throw new IllegalArgumentException(key + " must be a boolean when specified");
        }
        return Optional.of(environment.getRequiredProperty(key, Boolean.class));
    }

    private Stored read(boolean lock) {
        String sql = lock ? READ_POLICY + " for update" : READ_POLICY;
        return Objects.requireNonNull(jdbc.queryForObject(
                sql,
                (row, index) -> new Stored(
                        row.getBoolean("local_enabled"),
                        row.getBoolean("external_enabled"),
                        row.getLong("policy_version"))));
    }

    enum Kind {
        /** Self-service creation of an account with a local password. */
        LOCAL,
        /** Creation after a successful external identity authentication. */
        EXTERNAL;

        private String auditEvent(boolean enabled) {
            if (this == LOCAL) {
                return enabled ? "signup.local.opened" : "signup.local.closed";
            }
            return enabled ? "signup.external.opened" : "signup.external.closed";
        }
    }

    record Status(Setting local, Setting external, long version) {}

    record Setting(boolean enabled, String source) {}

    private record Stored(boolean local, boolean external, long version) {
        boolean enabled(Kind kind) {
            return kind == Kind.LOCAL ? local : external;
        }
    }
}
