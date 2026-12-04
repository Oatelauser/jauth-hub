package io.github.oatelauser.jauthhub;

import static io.github.oatelauser.jauthhub.AccountRecovery.Outcome.CHANGED;
import static io.github.oatelauser.jauthhub.AccountRecovery.Outcome.INVALID_CHALLENGE;
import static io.github.oatelauser.jauthhub.AccountRecovery.Outcome.INVALID_CURRENT_PASSWORD;
import static io.github.oatelauser.jauthhub.AccountRecovery.Outcome.INVALID_PASSWORD;
import static io.github.oatelauser.jauthhub.AccountRecovery.Outcome.STALE_SESSION;
import static io.github.oatelauser.jauthhub.HostAccountTestSupport.localAuthority;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class AccountRecoveryIntegrationTest {

    private static final String EMAIL_POLICY = "verified-email";
    private static final String INTRANET_POLICY = "no-mail";
    private static final String ACCOUNT_NAME = "local-user";
    private static final String ADMIN_NAME = "local-admin";
    private static final String ACCOUNT_EMAIL = "local-user@example.org";
    private static final String CLIENT_ID = "app-fixture";
    private static final String VERSION_QUERY = "select security_version from jauth_local_account where id = ?";
    private static final String GRANTS_QUERY = "select count(*) from oauth2_authorization where principal_name = ?";
    private static final String MFA_QUERY = "select count(*) from jauth_mfa_credential where account_id = ?";
    private static final String AUDIT_QUERY = "select event_type from jauth_security_audit where target_account_id = ?";
    private static final long TIMEOUT_SECONDS = 10;
    private static final int TEST_BCRYPT_COST = 10;

    private final String accountId = UUID.randomUUID().toString();
    private final String adminId = UUID.randomUUID().toString();
    private final String originalPassword = UUID.randomUUID().toString();
    private final String replacementPassword = UUID.randomUUID().toString();
    private final PasswordEncoder passwords = new BCryptPasswordEncoder(TEST_BCRYPT_COST);
    private final DriverManagerDataSource h2 =
            new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");

    @TempDir
    Path directory;

    @Test
    void passwordChangeRevokesOnlyTargetAccessPreservesMfaAndRejectsOlderPasswordProof() {
        Flyway.configure()
                .dataSource(h2)
                .locations("classpath:jauth/db/migration/h2")
                .target("9")
                .load()
                .migrate();
        try (var node = node(h2, EMAIL_POLICY)) {
            JdbcTemplate jdbc = node.getBean(JdbcTemplate.class);
            seedAccount(jdbc, accountId, ACCOUNT_NAME, ACCOUNT_EMAIL, false, true);
            seedAccount(jdbc, adminId, ADMIN_NAME, null, true, true);
            seedMfa(jdbc, accountId);
            seedGrants(jdbc, accountId);
            seedGrants(jdbc, adminId);
            migrateH2();

            var recovery = node.getBean(AccountRecovery.class);
            var browserSession = browserSession(accountId, false, 0);
            var oldProof = UsernamePasswordAuthenticationToken.authenticated(
                    new LocalAccountServiceImpl(new JdbcAccountDirectory(jdbc, localAuthority(jdbc)))
                            .loadUserByUsername(ACCOUNT_NAME),
                    null,
                    List.of());
            assertThat(recovery.changePassword(browserSession, originalPassword, "short"))
                    .isEqualTo(INVALID_PASSWORD);
            assertThat(recovery.changePassword(browserSession, replacementPassword, replacementPassword))
                    .isEqualTo(INVALID_CURRENT_PASSWORD);
            var pending = recovery.requestByEmail(ACCOUNT_EMAIL).orElseThrow();

            assertThat(recovery.changePassword(browserSession, originalPassword, replacementPassword))
                    .isEqualTo(CHANGED);
            assertThat(recovery.changePassword(browserSession, replacementPassword, originalPassword))
                    .isEqualTo(STALE_SESSION);
            assertThat(recovery.consume(pending.token(), originalPassword)).isEqualTo(INVALID_CHALLENGE);
            assertReplacementPassword(jdbc, accountId);
            assertAccessRevoked(jdbc, accountId);
            assertThat(jdbc.queryForObject(GRANTS_QUERY, Integer.class, adminId))
                    .isEqualTo(3);
            assertMfaState(jdbc, accountId, 1);
            assertThat(jdbc.queryForList(AUDIT_QUERY, String.class, accountId))
                    .containsExactlyInAnyOrder("account.password_reset_requested", "account.password_changed");
            assertRejectedPasswordProof(jdbc, oldProof);
        }
    }

    @Test
    void verifiedEmailChallengeUsesDigestAndExpiryWithoutRemovingMfa() {
        migrateH2();
        try (var node = node(h2, EMAIL_POLICY)) {
            JdbcTemplate jdbc = node.getBean(JdbcTemplate.class);
            seedAccount(jdbc, accountId, ACCOUNT_NAME, ACCOUNT_EMAIL, false, true);
            seedAccount(jdbc, adminId, ADMIN_NAME, "external-user@example.org", false, false);
            seedMfa(jdbc, accountId);
            var recovery = node.getBean(AccountRecovery.class);
            assertThat(recovery.requestByEmail("missing@example.org")).isEmpty();
            assertThat(recovery.requestByEmail("external-user@example.org")).isEmpty();
            assertThat(recovery.requestByEmail("invalid")).isEmpty();
            var expired = recovery.requestByEmail("LOCAL-USER@example.org").orElseThrow();
            assertThat(expired.email()).isEqualTo(ACCOUNT_EMAIL);
            assertThat(expired.toString()).doesNotContain(expired.token(), expired.email());
            assertThat(jdbc.queryForObject("select token_digest from jauth_password_reset", String.class))
                    .isEqualTo(AccountProof.digest(expired.token()))
                    .isNotEqualTo(expired.token());
            assertThat(recovery.requestByEmail(ACCOUNT_EMAIL)).isEmpty();
            expireChallenge(jdbc);
            assertThat(recovery.consume(expired.token(), replacementPassword)).isEqualTo(INVALID_CHALLENGE);

            var fresh = recovery.requestByEmail(ACCOUNT_EMAIL).orElseThrow();
            assertThat(recovery.consume(fresh.token(), "short")).isEqualTo(INVALID_PASSWORD);
            assertThat(recovery.consume(fresh.token(), replacementPassword)).isEqualTo(CHANGED);
            assertThat(recovery.consume(fresh.token(), originalPassword)).isEqualTo(INVALID_CHALLENGE);
            assertReplacementPassword(jdbc, accountId);
            assertMfaState(jdbc, accountId, 1);
        }
    }

    @Test
    void intranetRequiresCurrentAdministratorAndMfaResetClearsAllFactors() {
        migrateH2();
        try (var node = node(h2, INTRANET_POLICY)) {
            JdbcTemplate jdbc = node.getBean(JdbcTemplate.class);
            seedAccount(jdbc, accountId, ACCOUNT_NAME, ACCOUNT_EMAIL, false, true);
            seedAccount(jdbc, adminId, ADMIN_NAME, null, true, true);
            seedMfa(jdbc, accountId);
            var recovery = node.getBean(AccountRecovery.class);
            var ordinary = browserSession(accountId, false, 0);
            var falseRole = browserSession(accountId, true, 0);
            var stale = browserSession(adminId, true, 1);
            var admin = browserSession(adminId, true, 0);
            assertThat(recovery.requestByEmail(ACCOUNT_EMAIL)).isEmpty();
            assertThat(recovery.issueIntranet(ordinary, accountId)).isEmpty();
            assertThat(recovery.issueIntranet(falseRole, accountId)).isEmpty();
            assertThat(recovery.issueIntranet(stale, accountId)).isEmpty();

            var challenge = recovery.issueIntranet(admin, accountId).orElseThrow();
            assertThat(challenge.email()).isNull();
            seedGrants(jdbc, accountId);
            assertThat(recovery.resetMfa(stale, accountId)).isFalse();
            assertThat(recovery.resetMfa(admin, accountId)).isTrue();
            assertThat(recovery.consume(challenge.token(), replacementPassword)).isEqualTo(INVALID_CHALLENGE);
            assertMfaState(jdbc, accountId, 0);
            assertAccessRevoked(jdbc, accountId);
            assertThat(jdbc.queryForList(AUDIT_QUERY, String.class, accountId))
                    .containsExactlyInAnyOrder("account.intranet_reset_issued", "account.mfa_reset");
        }
    }

    @Test
    void emergencyRecoveryFileUpdatesExistingAdminOnceAndCannotTargetOrdinaryUser() throws Exception {
        migrateH2();
        try (var node = node(h2, INTRANET_POLICY)) {
            JdbcTemplate jdbc = node.getBean(JdbcTemplate.class);
            seedAccount(jdbc, accountId, ACCOUNT_NAME, null, false, true);
            seedAccount(jdbc, adminId, ADMIN_NAME, null, true, true);
            seedMfa(jdbc, adminId);
            seedGrants(jdbc, adminId);
            String recoveryId = UUID.randomUUID().toString();
            Path file = directory.resolve("recovery.properties");
            writeRecoveryFile(file, recoveryId, ACCOUNT_NAME);
            var recovery = new AdminEmergencyRecovery(
                    jdbc,
                    node.getBean(PlatformTransactionManager.class),
                    node.getBean(AccountRecovery.class),
                    file.toString());
            var arguments = new DefaultApplicationArguments();
            assertThatThrownBy(() -> recovery.run(arguments)).hasMessageContaining("enabled administrator");
            assertThat(jdbc.queryForObject(VERSION_QUERY, Long.class, accountId))
                    .isZero();

            writeRecoveryFile(file, recoveryId, ADMIN_NAME);
            recovery.run(arguments);
            recovery.run(arguments);
            assertReplacementPassword(jdbc, adminId);
            assertMfaState(jdbc, adminId, 0);
            assertAccessRevoked(jdbc, adminId);
            assertThat(jdbc.queryForList(AUDIT_QUERY, String.class, adminId))
                    .containsExactly("admin.emergency_recovered");
            assertThat(jdbc.queryForList("select recovery_id from jauth_admin_recovery_receipt", String.class))
                    .containsExactly(recoveryId);
        }
    }

    @Test
    void h2ChallengeCanOnlyBeConsumedByOneInstance() throws Exception {
        migrateH2();
        assertSingleUseAcrossInstances(h2);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JAUTH_TEST_POSTGRES_URL", matches = "jdbc:postgresql:.*")
    void postgresChallengeCanOnlyBeConsumedByOneInstance() throws Exception {
        String baseUrl = System.getenv("JAUTH_TEST_POSTGRES_URL");
        String schema = "jauth_recovery_" + UUID.randomUUID().toString().replace("-", "");
        String separator = baseUrl.contains("?") ? "&" : "?";
        var postgres = new DriverManagerDataSource(
                baseUrl + separator + "currentSchema=" + schema,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        var database = Flyway.configure()
                .dataSource(postgres)
                .schemas(schema)
                .locations("classpath:jauth/db/migration/postgresql")
                .cleanDisabled(false)
                .load();
        try {
            database.migrate();
            assertSingleUseAcrossInstances(postgres);
        } finally {
            database.clean();
        }
    }

    private void assertSingleUseAcrossInstances(DriverManagerDataSource source) throws Exception {
        try (var first = node(source, EMAIL_POLICY);
                var peer = node(source, EMAIL_POLICY)) {
            JdbcTemplate jdbc = first.getBean(JdbcTemplate.class);
            seedAccount(jdbc, accountId, ACCOUNT_NAME, ACCOUNT_EMAIL, false, true);
            seedMfa(jdbc, accountId);
            seedGrants(jdbc, accountId);
            var initial = first.getBean(AccountRecovery.class);
            var challenge = initial.requestByEmail(ACCOUNT_EMAIL).orElseThrow();
            var barrier = new CyclicBarrier(2);
            var a = consume(barrier, initial, challenge.token());
            var b = consume(barrier, peer.getBean(AccountRecovery.class), challenge.token());
            assertThat(List.of(a.get(TIMEOUT_SECONDS, TimeUnit.SECONDS), b.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(CHANGED, INVALID_CHALLENGE);
            assertReplacementPassword(jdbc, accountId);
            assertAccessRevoked(jdbc, accountId);
            assertMfaState(jdbc, accountId, 1);
        }
    }

    private CompletableFuture<AccountRecovery.Outcome> consume(
            CyclicBarrier barrier, AccountRecovery recovery, String challenge) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Fixture interrupted", exception);
            } catch (BrokenBarrierException | TimeoutException exception) {
                throw new IllegalStateException("Fixture barrier failed", exception);
            }
            return recovery.consume(challenge, replacementPassword);
        });
    }

    private void migrateH2() {
        Flyway.configure()
                .dataSource(h2)
                .locations("classpath:jauth/db/migration/h2")
                .load()
                .migrate();
    }

    private AnnotationConfigApplicationContext node(DriverManagerDataSource source, String policy) {
        var context = new AnnotationConfigApplicationContext();
        context.register(TransactionConfiguration.class);
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(source));
        context.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(source));
        context.registerBean(AccountRecovery.class, () -> {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            return new AccountRecovery(
                    jdbc,
                    passwords,
                    new AccountAccessRevocation(jdbc),
                    new SecurityAudit(jdbc, 180),
                    localAuthority(jdbc),
                    policy);
        });
        context.refresh();
        return context;
    }

    private void seedAccount(
            JdbcTemplate jdbc, String id, String username, String email, boolean admin, boolean localPassword) {
        jdbc.update("""
                insert into jauth_local_account (id, username, password_hash, verified_email, enabled, is_admin)
                values (?, ?, ?, ?, true, ?)
                """, id, username, localPassword ? passwords.encode(originalPassword) : null, email, admin);
    }

    private static void seedMfa(JdbcTemplate jdbc, String id) {
        jdbc.update("""
                insert into jauth_mfa_credential (account_id, encrypted_secret, last_accepted_step)
                values (?, ?, 0)
                """, id, "encrypted-fixture");
        jdbc.update("insert into jauth_mfa_recovery_code (account_id, code_digest) values (?, ?)", id, id);
        jdbc.update("insert into jauth_mfa_attempt (account_id, window_number, attempt_count) values (?, 0, 1)", id);
    }

    private static void seedGrants(JdbcTemplate jdbc, String accountId) {
        String familyId = UUID.randomUUID().toString();
        String archiveId = UUID.randomUUID().toString();
        String codeId = UUID.randomUUID().toString();
        jdbc.update(
                """
                insert into oauth2_authorization
                    (id, registered_client_id, principal_name, authorization_grant_type, access_token_value, refresh_token_value)
                values (?, ?, ?, 'authorization_code', ?, ?)
                """, familyId, CLIENT_ID, accountId, familyId, UUID.randomUUID().toString());
        jdbc.update("""
                insert into oauth2_authorization
                    (id, registered_client_id, principal_name, authorization_grant_type, jauth_parent_authorization_id)
                values (?, ?, ?, 'authorization_code', ?)
                """, archiveId, CLIENT_ID, accountId, familyId);
        jdbc.update("""
                insert into oauth2_authorization
                    (id, registered_client_id, principal_name, authorization_grant_type, authorization_code_value)
                values (?, ?, ?, 'authorization_code', ?)
                """, codeId, CLIENT_ID, accountId, codeId);
        jdbc.update(
                "insert into jauth_spent_refresh (token_digest, authorization_id) values (?, ?)", familyId, familyId);
        jdbc.update("""
                insert into oauth2_authorization_consent (registered_client_id, principal_name, authorities)
                values (?, ?, 'SCOPE_openid')
                """, CLIENT_ID, accountId);
    }

    private void assertReplacementPassword(JdbcTemplate jdbc, String id) {
        String hash =
                jdbc.queryForObject("select password_hash from jauth_local_account where id = ?", String.class, id);
        assertThat(passwords.matches(replacementPassword, hash)).isTrue();
        assertThat(passwords.matches(originalPassword, hash)).isFalse();
    }

    private static void assertAccessRevoked(JdbcTemplate jdbc, String id) {
        assertThat(jdbc.queryForObject(VERSION_QUERY, Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject(GRANTS_QUERY, Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from oauth2_authorization_consent where principal_name = ?
                """, Integer.class, id)).isEqualTo(1);
    }

    private static void assertMfaState(JdbcTemplate jdbc, String id, int expected) {
        assertThat(jdbc.queryForObject(MFA_QUERY, Integer.class, id)).isEqualTo(expected);
        assertThat(jdbc.queryForObject(
                        "select count(*) from jauth_mfa_recovery_code where account_id = ?", Integer.class, id))
                .isEqualTo(expected);
        assertThat(jdbc.queryForObject(
                        "select count(*) from jauth_mfa_attempt where account_id = ?", Integer.class, id))
                .isEqualTo(expected);
    }

    private static void assertRejectedPasswordProof(JdbcTemplate jdbc, UsernamePasswordAuthenticationToken oldProof) {
        var flow = new MfaBrowserFlow(
                new BrowserAccountSessions(
                        new JdbcAccountDirectory(jdbc, localAuthority(jdbc)), mock(BrowserSessionPolicy.class)),
                mock(MfaCredentials.class));
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        flow.passwordSucceeded(request, response, oldProof, false);
        assertThat(response.getRedirectedUrl()).isEqualTo("/login?error");
        assertThat(flow.current(request)).isEmpty();
    }

    private static void expireChallenge(JdbcTemplate jdbc) {
        OffsetDateTime ago = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1);
        jdbc.update("update jauth_password_reset set issued_at = ?, expires_at = ?", ago, ago);
    }

    private void writeRecoveryFile(Path file, String recoveryId, String username) throws Exception {
        Files.writeString(
                file,
                "recoveryId=%s%nusername=%s%npasswordHash=%s%n"
                        .formatted(recoveryId, username, passwords.encode(replacementPassword)));
    }

    private static UsernamePasswordAuthenticationToken browserSession(String id, boolean admin, long version) {
        var roles = AuthorityUtils.createAuthorityList(admin ? "ROLE_ADMIN" : "ROLE_USER");
        var authentication = UsernamePasswordAuthenticationToken.authenticated(id, null, roles);
        authentication.setDetails(Map.of("securityVersion", Long.toString(version)));
        return authentication;
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionConfiguration {}
}
