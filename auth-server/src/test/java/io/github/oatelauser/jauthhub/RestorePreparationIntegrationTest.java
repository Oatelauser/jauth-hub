package io.github.oatelauser.jauthhub;

import static io.github.oatelauser.jauthhub.HostAccountTestSupport.localAuthority;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class RestorePreparationIntegrationTest {

    private static final String SNAPSHOT = "backup-2026-12-02T18:00Z";
    private static final String REVIEW = "reconciliation/SEC-42";
    private static final String POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";
    private static final String USERNAME = "restored-user";
    private static final String DELETE_NAME = "formerly-deleted";
    private static final String DISABLE_NAME = "formerly-disabled";
    private static final String UPSTREAM_STATE = "upstreamInteraction";
    private static final String H2 = "h2";
    private static final String EXISTING_BASELINE = "14";
    private static final String DATASOURCE_PROPERTY = "spring.datasource.url";
    private static final String MAINTENANCE_PROPERTY = "jauth.restore.maintenance";
    private static final long EXPECTED_OLD_VERSION = 8;
    private static final int TEST_BCRYPT_COST = 10;
    private static final Instant NOW = Instant.parse("2026-12-02T20:00:00Z");
    private static final long CLOSED_TOTP_STEP = NOW.getEpochSecond() / TotpCodes.STEP_SECONDS + 1;

    private final String memberId = UUID.randomUUID().toString();
    private final String deletedId = UUID.randomUUID().toString();
    private final String disabledId = UUID.randomUUID().toString();
    private final String oldPassword = UUID.randomUUID().toString();
    private final String replacement = UUID.randomUUID().toString();
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(TEST_BCRYPT_COST);

    @TempDir
    Path directory;

    @Test
    void restoresAnActualH2SnapshotThenRequiresPostSnapshotReview() throws Exception {
        Path live = directory.resolve("live");
        Path restored = directory.resolve("restored");
        var original = h2(live);
        flyway(original, H2).target(EXISTING_BASELINE).load().migrate();
        var liveData = new JdbcTemplate(original);
        seedSnapshot(liveData);
        Files.copy(Path.of(live + ".mv.db"), Path.of(restored + ".mv.db"));
        flyway(original, H2).load().migrate();
        replayFromAuthoritativeRecords(liveData);
        assertReappliedSecurityChanges(liveData);

        var recovered = h2(restored);
        flyway(recovered, H2).load().migrate();
        verifyRecovery(recovered);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void postgresBlocksUnreviewedRestoredStateAndClearsEveryProof() throws Exception {
        String schema = "jauth_restore_" + UUID.randomUUID().toString().replace("-", "");
        String base = System.getenv(POSTGRES_URL);
        String separator = base.contains("?") ? "&" : "?";
        var source = new DriverManagerDataSource(
                base + separator + "currentSchema=" + schema,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        var database = flyway(source, "postgresql")
                .schemas(schema)
                .cleanDisabled(false)
                .load();
        try {
            flyway(source, "postgresql")
                    .schemas(schema)
                    .target(EXISTING_BASELINE)
                    .load()
                    .migrate();
            seedSnapshot(new JdbcTemplate(source));
            database.migrate();
            verifyRecovery(source);
        } finally {
            database.clean();
        }
    }

    @Test
    void rejectsIncompleteProofBeforeItCanReleaseAnyDatabase() throws Exception {
        Path proof = directory.resolve("review.properties");
        Files.writeString(proof, """
                restoreId=%s
                snapshotRef=%s
                reviewRef=%s
                accountsReconciled=true
                credentialsReconciled=true
                identitiesAndCertificatesReconciled=true
                clientsAndScopesReconciled=true
                """.formatted(UUID.randomUUID(), SNAPSHOT, REVIEW));
        assertThatThrownBy(() -> RestoreCommand.run(new String[] {"restore", "reconcile", proof.toString()}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Restore review is incomplete: signingReconciled");
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void launcherPreparesOldFileAndRefusesNormalBootUntilMatchingReview() throws Exception {
        Path restored = directory.resolve("launcher");
        var source = h2(restored);
        var jdbc = new JdbcTemplate(source);
        flyway(source, H2).target(EXISTING_BASELINE).load().migrate();
        var previousUrl = System.setProperty(DATASOURCE_PROPERTY, source.getUrl() + ";IFEXISTS=TRUE");
        var previousMaintenance = System.setProperty(MAINTENANCE_PROPERTY, "true");
        try {
            Path unrelated = writeProof(UUID.randomUUID().toString());
            assertThatThrownBy(() -> launch("reconcile", unrelated.toString())).isInstanceOf(RuntimeException.class);
            assertThat(flyway(source, H2).load().info().current().getVersion().getVersion())
                    .isEqualTo(EXISTING_BASELINE);

            launch("prepare", SNAPSHOT);
            var prepared = RestorePreparation.current(jdbc);
            assertThat(prepared.pending()).isTrue();
            System.setProperty(MAINTENANCE_PROPERTY, "false");
            assertThatThrownBy(() -> AuthServerApplication.main(
                            new String[] {"--server.port=0", "--jauth.data-dir=" + directory}))
                    .hasStackTraceContaining("A database restore still requires reconciliation");

            System.setProperty(MAINTENANCE_PROPERTY, "true");
            launch("reconcile", writeProof(prepared.restoreId()).toString());
            assertThat(RestorePreparation.current(jdbc).pending()).isFalse();
        } finally {
            restoreProperty(MAINTENANCE_PROPERTY, previousMaintenance);
            restoreProperty(DATASOURCE_PROPERTY, previousUrl);
        }
    }

    private static void launch(String operation, String value) {
        AuthServerApplication.main(new String[] {"restore", operation, value});
    }

    private static void restoreProperty(String key, String former) {
        if (former == null) {
            System.clearProperty(key);
            return;
        }
        System.setProperty(key, former);
    }

    private void verifyRecovery(DriverManagerDataSource source) throws Exception {
        var jdbc = new JdbcTemplate(source);
        var environment = new MockEnvironment();
        var operations =
                new RestorePreparation(jdbc, new JdbcTransactionManager(source), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(new RestoreMaintenanceGate(jdbc, environment).generation()).isNull();
        assertRestoredRecordsStillRequireReview(jdbc);
        seedExternalSignupProof(jdbc);
        String first = operations.prepare(SNAPSHOT);
        long firstEpoch = epoch(jdbc);
        String restoreId = operations.prepare(SNAPSHOT);
        assertThat(restoreId).isNotEqualTo(first);
        assertThat(epoch(jdbc)).isNotEqualTo(firstEpoch).isGreaterThanOrEqualTo(1L << 62);
        assertThat(AccountSecurityVersion.matches(
                        Map.of(AccountSecurityVersion.KEY, Long.toString(EXPECTED_OLD_VERSION)), epoch(jdbc)))
                .isFalse();
        assertRetiredProofs(jdbc);
        assertThatThrownBy(() -> new RestoreMaintenanceGate(jdbc, environment))
                .hasMessage("A database restore still requires reconciliation");
        assertThatThrownBy(() -> operations.reconcile(new RestoreReview(first, SNAPSHOT, REVIEW)))
                .hasMessage("Review does not match the pending restore and snapshot");
        assertThatThrownBy(() -> operations.reconcile(new RestoreReview(restoreId, "different-snapshot", REVIEW)))
                .hasMessage("Review does not match the pending restore and snapshot");
        assertThat(RestorePreparation.current(jdbc).pending()).isTrue();
        assertThat(jdbc.queryForList("select event_type from jauth_security_audit", String.class))
                .containsOnly("restore.prepared");
        assertRestoredRecordsStillRequireReview(jdbc);

        replayFromAuthoritativeRecords(jdbc);
        seedExternalSignupProof(jdbc);
        jdbc.update("""
                insert into oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type)
                values (?, 'copied-app', ?, 'authorization_code')
                """, UUID.randomUUID().toString(), memberId);
        operations.reconcile(readProof(restoreId));
        assertThatThrownBy(() -> operations.reconcile(new RestoreReview(restoreId, SNAPSHOT, REVIEW)))
                .hasMessage("Review does not match the pending restore and snapshot");
        var gate = new RestoreMaintenanceGate(jdbc, environment);
        assertThat(gate.generation()).isEqualTo(restoreId);
        assertThat(RestorePreparation.current(jdbc).pending()).isFalse();
        assertThatThrownBy(() -> new RestoreMaintenanceGate(
                        jdbc, new MockEnvironment().withProperty("jauth.restore.maintenance", "true")))
                .hasMessage("Restore maintenance blocks normal authorization server startup");
        assertReappliedSecurityChanges(jdbc);
        assertRetiredProofs(jdbc);
        assertOldAnonymousSessionIsReplaced(gate);
    }

    private void seedSnapshot(JdbcTemplate jdbc) {
        seedAccount(jdbc, memberId, USERNAME);
        seedAccount(jdbc, deletedId, DELETE_NAME);
        seedAccount(jdbc, disabledId, DISABLE_NAME);
        jdbc.update("""
                insert into jauth_upstream_identity (provider_id, issuer, subject, local_account_id)
                values ('restore-fixture', 'https://upstream.example.test', 'upstream-user', ?)
                """, memberId);
        seedProofs(jdbc);
    }

    private void seedProofs(JdbcTemplate jdbc) {
        String id = UUID.randomUUID().toString();
        var expiry = OffsetDateTime.ofInstant(NOW.plusSeconds(60), ZoneOffset.UTC);
        jdbc.update("""
                insert into spring_session (primary_id, session_id, creation_time, last_access_time,
                    max_inactive_interval, expiry_time, principal_name)
                values (?, ?, 0, 0, 1, 1, ?)
                """, id, id, memberId);
        jdbc.update("""
                insert into oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type,
                    authorization_code_value, access_token_value, refresh_token_value)
                values (?, 'restore-app', ?, 'authorization_code', 'code-digest', 'access-digest', 'refresh-digest')
                """, id, memberId);
        jdbc.update("insert into jauth_spent_refresh (token_digest, authorization_id) values ('spent-refresh', ?)", id);
        jdbc.update("""
                insert into oauth2_authorization_consent (registered_client_id, principal_name, authorities)
                values ('restore-app', ?, 'SCOPE_openid')
                """, memberId);
        jdbc.update("""
                insert into jauth_password_reset (account_id, token_digest, security_version, issued_at, expires_at)
                values (?, 'password-proof-digest', 7, current_timestamp, ?)
                """, memberId, expiry);
        jdbc.update("""
                insert into jauth_registration_pending (token_digest, email, username, password_hash, browser_digest, expires_at)
                values ('signup-proof-digest', 'fixture@example.test', 'pending', 'unused-fixture', 'browser-digest', ?)
                """, expiry);
        jdbc.update("""
                insert into jauth_mfa_credential (account_id, encrypted_secret, last_accepted_step)
                values (?, 'sealed-fixture', 0)
                """, memberId);
        jdbc.update("""
                insert into jauth_mfa_recovery_code (account_id, code_digest) values (?, 'recovery-digest')
                """, memberId);
    }

    private static void seedExternalSignupProof(JdbcTemplate jdbc) {
        jdbc.update("""
                insert into jauth_external_signup_pending
                (confirmation_id, token_digest, email, username, browser_digest, expires_at, delivered)
                values (?, 'upstream-proof-digest', 'external@example.test', 'pending-external',
                    'browser-digest', current_timestamp, true)
                """, UUID.randomUUID().toString());
    }

    private void assertRetiredProofs(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("""
                select (select count(*) from spring_session)
                    + (select count(*) from oauth2_authorization)
                    + (select count(*) from jauth_spent_refresh)
                    + (select count(*) from oauth2_authorization_consent)
                    + (select count(*) from jauth_password_reset)
                    + (select count(*) from jauth_registration_pending)
                    + (select count(*) from jauth_external_signup_pending)
                    + (select count(*) from jauth_mfa_recovery_code)
                """, Long.class)).isZero();
        assertThat(jdbc.queryForObject("""
                select last_accepted_step from jauth_mfa_credential where account_id = ?
                """, Long.class, memberId)).isEqualTo(CLOSED_TOTP_STEP);
    }

    private void replayFromAuthoritativeRecords(JdbcTemplate jdbc) {
        jdbc.update("""
                update jauth_local_account set username = ?, password_hash = null, verified_email = null,
                    enabled = false, deletion_requested_at = current_timestamp, deletion_started_at = current_timestamp,
                    deleted_at = current_timestamp where id = ?
                """, "~deleted:" + deletedId, deletedId);
        jdbc.update("update jauth_local_account set enabled = false where id = ?", disabledId);
        jdbc.update(
                "update jauth_local_account set password_hash = ? where id = ?",
                passwords.encode(replacement),
                memberId);
        jdbc.update("delete from jauth_upstream_identity where local_account_id = ?", memberId);
    }

    private void assertRestoredRecordsStillRequireReview(JdbcTemplate jdbc) {
        var accounts = new LocalAccountServiceImpl(new JdbcAccountDirectory(jdbc, localAuthority(jdbc)));
        assertThat(accounts.loadUserByUsername(DELETE_NAME).isEnabled()).isTrue();
        assertThat(accounts.loadUserByUsername(DISABLE_NAME).isEnabled()).isTrue();
        assertThat(passwords.matches(
                        oldPassword, accounts.loadUserByUsername(USERNAME).getPassword()))
                .isTrue();
        assertThat(jdbc.queryForObject("select count(*) from jauth_upstream_identity", Integer.class))
                .isEqualTo(1);
    }

    private void assertReappliedSecurityChanges(JdbcTemplate jdbc) {
        var accounts = new LocalAccountServiceImpl(new JdbcAccountDirectory(jdbc, localAuthority(jdbc)));
        assertThatThrownBy(() -> accounts.loadUserByUsername(DELETE_NAME))
                .isInstanceOf(UsernameNotFoundException.class);
        assertThat(accounts.loadUserByUsername(DISABLE_NAME).isEnabled()).isFalse();
        String hash = accounts.loadUserByUsername(USERNAME).getPassword();
        assertThat(passwords.matches(replacement, hash)).isTrue();
        assertThat(passwords.matches(oldPassword, hash)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from jauth_upstream_identity", Integer.class))
                .isZero();
    }

    private void seedAccount(JdbcTemplate jdbc, String id, String name) {
        jdbc.update("""
                insert into jauth_local_account (id, username, password_hash, verified_email, enabled, security_version)
                values (?, ?, ?, ?, true, 7)
                """, id, name, passwords.encode(oldPassword), name + "@example.test");
    }

    private static void assertOldAnonymousSessionIsReplaced(RestoreMaintenanceGate gate) throws Exception {
        var filter = new RestoredSessionGenerationFilter(gate);
        var discarded = new MockHttpSession();
        discarded.setAttribute(UPSTREAM_STATE, "old-callback");
        var incoming = new MockHttpServletRequest();
        incoming.setSession(discarded);
        filter.doFilter(incoming, new MockHttpServletResponse(), (request, response) -> {
            var current = ((jakarta.servlet.http.HttpServletRequest) request).getSession();
            assertThat(current.getId()).isNotEqualTo(discarded.getId());
            assertThat(current.getAttribute(UPSTREAM_STATE)).isNull();
            current.setAttribute(UPSTREAM_STATE, "new-callback");
        });
        assertThat(discarded.isInvalid()).isTrue();
        var subsequent = new MockHttpServletRequest();
        subsequent.setSession(incoming.getSession());
        filter.doFilter(
                subsequent,
                new MockHttpServletResponse(),
                (request, response) -> assertThat(((jakarta.servlet.http.HttpServletRequest) request)
                                .getSession()
                                .getAttribute(UPSTREAM_STATE))
                        .isEqualTo("new-callback"));
    }

    private RestoreReview readProof(String restoreId) throws Exception {
        return RestoreReview.read(writeProof(restoreId));
    }

    private Path writeProof(String restoreId) throws Exception {
        Path proof = directory.resolve("review.properties");
        Files.writeString(proof, """
                restoreId=%s
                snapshotRef=%s
                reviewRef=%s
                accountsReconciled=true
                credentialsReconciled=true
                identitiesAndCertificatesReconciled=true
                clientsAndScopesReconciled=true
                signingReconciled=true
                """.formatted(restoreId, SNAPSHOT, REVIEW));
        return proof;
    }

    private long epoch(JdbcTemplate jdbc) {
        return java.util.Objects.requireNonNull(jdbc.queryForObject(
                "select security_version from jauth_local_account where id = ?", Long.class, memberId));
    }

    private static DriverManagerDataSource h2(Path file) {
        return new DriverManagerDataSource("jdbc:h2:file:" + file, "sa", "");
    }

    private static FluentConfiguration flyway(DriverManagerDataSource source, String vendor) {
        return Flyway.configure().dataSource(source).locations("classpath:jauth/db/migration/" + vendor);
    }
}
