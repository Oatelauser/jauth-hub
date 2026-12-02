package io.github.oatelauser.jauthhub;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class RestorePreparation {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long RESTORE_EPOCH_MIN = 1L << 62;
    private static final long RESTORE_EPOCH_RANGE = 1L << 61;
    private static final String CONTROL_QUERY = """
            select restore_id, snapshot_ref, prepared_at is not null and reconciled_at is null as pending
            from jauth_restore_control where marker_id = 1
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;

    RestorePreparation(JdbcTemplate jdbc, PlatformTransactionManager transactions, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    String prepare(String snapshotRef) {
        RestoreReview.requireReference(snapshotRef);
        return Objects.requireNonNull(transactions.execute(status -> {
            control(jdbc, true);
            String restoreId = UUID.randomUUID().toString();
            invalidateProofs();
            jdbc.update("""
                    update jauth_restore_control set restore_id = ?, snapshot_ref = ?, prepared_at = current_timestamp,
                        reconciled_at = null, review_ref = null where marker_id = 1
                    """, restoreId, snapshotRef);
            audit("restore.prepared");
            return restoreId;
        }));
    }

    void reconcile(RestoreReview review) {
        transactions.executeWithoutResult(status -> {
            Control prepared = control(jdbc, true);
            if (!prepared.pending()
                    || !review.restoreId().equals(prepared.restoreId())
                    || !review.snapshotRef().equals(prepared.snapshotRef())) {
                throw new IllegalStateException("Review does not match the pending restore and snapshot");
            }
            // Reviewed imports may contain old proofs. Nothing ephemeral survives the final release transaction.
            invalidateProofs();
            jdbc.update("""
                    update jauth_restore_control set reconciled_at = current_timestamp, review_ref = ?
                    where marker_id = 1
                    """, review.reviewRef());
            audit("restore.reconciled");
        });
    }

    static Control current(JdbcTemplate jdbc) {
        return control(jdbc, false);
    }

    private void invalidateProofs() {
        jdbc.update("delete from spring_session");
        jdbc.update("delete from oauth2_authorization");
        jdbc.update("delete from oauth2_authorization_consent");
        jdbc.update("delete from jauth_password_reset");
        jdbc.update("delete from jauth_registration_pending");
        jdbc.update("delete from jauth_external_signup_pending");
        jdbc.update("delete from jauth_mfa_recovery_code");
        // Adding one can revive a Redis proof created after the snapshot with exactly that version.
        // A fresh high-range value also leaves at least 2^61 ordinary increments before overflow.
        long newVersion = RESTORE_EPOCH_MIN + RANDOM.nextLong(RESTORE_EPOCH_RANGE);
        jdbc.update("update jauth_local_account set security_version = ?", newVersion);
        long latestAcceptedStep = Math.floorDiv(clock.instant().getEpochSecond(), TotpCodes.STEP_SECONDS) + 1;
        // Preserve configured factors and consume every TOTP step still usable across the restore boundary.
        jdbc.update("""
                update jauth_mfa_credential set last_accepted_step = ?
                where last_accepted_step < ?
                """, latestAcceptedStep, latestAcceptedStep);
    }

    private void audit(String event) {
        jdbc.update(
                "insert into jauth_security_audit (event_id, event_type) values (?, ?)",
                UUID.randomUUID().toString(),
                event);
    }

    private static Control control(JdbcTemplate jdbc, boolean lock) {
        String query = lock ? CONTROL_QUERY + " for update" : CONTROL_QUERY;
        return Objects.requireNonNull(jdbc.queryForObject(
                query,
                (row, index) -> new Control(
                        row.getString("restore_id"), row.getString("snapshot_ref"), row.getBoolean("pending"))));
    }

    record Control(String restoreId, String snapshotRef, boolean pending) {}
}
