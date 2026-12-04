package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class LocalRegistrationIntegrationTest {

    private static final String BROWSER = "originating-session";
    private static final String ADDRESS = "owner@example.test";
    private static final String NO_MAIL = "no-mail";
    private static final String VERIFIED_EMAIL = "verified-email";
    private static final long TIMEOUT_SECONDS = 10L;
    private final String password = UUID.randomUUID().toString();

    @TempDir
    private Path scratch;

    private JdbcTemplate jdbc;
    private JdbcTransactionManager transactions;
    private MailSender smtp;
    private BCryptPasswordEncoder passwords;

    @BeforeEach
    void setup() {
        var dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:jauth/db/migration/h2")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(dataSource);
        transactions = new JdbcTransactionManager(dataSource);
        passwords = new BCryptPasswordEncoder(4);
        smtp = mock(MailSender.class);
    }

    @AfterEach
    void closeDatabase() {
        jdbc.execute("shutdown");
    }

    @Test
    void noMailSignupRemainsOptInAndDoesNotAssignAnEmail() {
        var closed = registration(false, NO_MAIL, true);
        assertThat(closed.register("member", password, ADDRESS, BROWSER)).isEqualTo(LocalRegistration.Outcome.CLOSED);
        var open = registration(true, NO_MAIL, false);
        assertThat(open.settings().available()).isTrue();
        assertThat(open.register("member", "字".repeat(25), ADDRESS, BROWSER))
                .isEqualTo(LocalRegistration.Outcome.INVALID_PASSWORD);
        assertThat(open.register("member", password, ADDRESS, BROWSER)).isEqualTo(LocalRegistration.Outcome.CREATED);
        assertThat(open.register("member", password, ADDRESS, BROWSER)).isEqualTo(LocalRegistration.Outcome.CONFLICT);
        assertThat(jdbc.queryForMap("select verified_email, is_admin, security_version from jauth_local_account"))
                .containsEntry("VERIFIED_EMAIL", null)
                .containsEntry("IS_ADMIN", false)
                .containsEntry("SECURITY_VERSION", 0L);
        String hash = jdbc.queryForObject("select password_hash from jauth_local_account", String.class);
        assertThat(passwords.matches(password, hash)).isTrue();
        verifyNoInteractions(smtp);
    }

    @Test
    void closingSignupRejectsAnAlreadyIssuedVerification() {
        String admin = "policy-admin";
        jdbc.update(
                "insert into jauth_local_account (id, username, is_admin, enabled) values (?, ?, true, true)",
                admin,
                admin);
        var access = new DeveloperAccess(jdbc, false);
        var audit = new SecurityAudit(jdbc, 180, Clock.systemUTC());
        var policy = new SignupPolicy(jdbc, transactions, access, audit, new MockEnvironment());
        policy.change(admin, SignupPolicy.Kind.LOCAL, true, 0);
        var registration = registration(policy, VERIFIED_EMAIL, true);
        assertThat(registration.register("pending-member", password, ADDRESS, BROWSER))
                .isEqualTo(LocalRegistration.Outcome.VERIFICATION_SENT);
        String proof = mailedToken();

        policy.change(admin, SignupPolicy.Kind.LOCAL, false, 1);
        assertThat(registration.verify(proof, BROWSER)).isEqualTo(LocalRegistration.Outcome.INVALID_VERIFICATION);
        assertThat(accountCount()).isEqualTo(1);

        var deployment = new MockEnvironment().withProperty(SignupPolicy.LOCAL_SETTING, "true");
        var pinned = new SignupPolicy(jdbc, transactions, access, audit, deployment);
        assertThat(pinned.status().local()).isEqualTo(new SignupPolicy.Setting(true, "deployment"));
        assertThatThrownBy(() -> pinned.change(admin, SignupPolicy.Kind.LOCAL, false, 2))
                .isInstanceOf(ClientRegistryException.class);
        assertThat(policy.status().local()).isEqualTo(new SignupPolicy.Setting(false, "database"));
        var blank = new MockEnvironment().withProperty(SignupPolicy.LOCAL_SETTING, " ");
        assertThatThrownBy(() -> new SignupPolicy(jdbc, transactions, access, audit, blank))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(SignupPolicy.LOCAL_SETTING);
    }

    @Test
    void verifiedEmailRequiresProofAndDoesNotRevealAnExistingMailbox() {
        var open = registration(true, VERIFIED_EMAIL, true);
        assertThat(open.register("member", password, "Owner@Example.Test", BROWSER))
                .isEqualTo(LocalRegistration.Outcome.VERIFICATION_SENT);
        assertThat(open.register("other", password, ADDRESS, "other-session"))
                .isEqualTo(LocalRegistration.Outcome.VERIFICATION_SENT);
        String token = mailedToken();
        assertThat(jdbc.queryForObject("select token_digest from jauth_registration_pending", String.class))
                .hasSize(64)
                .isNotEqualTo(token);
        assertThat(accountCount()).isZero();
        assertThat(open.verify(token, "other-session")).isEqualTo(LocalRegistration.Outcome.INVALID_VERIFICATION);
        assertThat(open.verify(token, BROWSER)).isEqualTo(LocalRegistration.Outcome.CREATED);
        assertThat(open.verify(token, BROWSER)).isEqualTo(LocalRegistration.Outcome.INVALID_VERIFICATION);
        assertThat(open.register("other", password, ADDRESS, "other-session"))
                .isEqualTo(LocalRegistration.Outcome.VERIFICATION_SENT);
        verify(smtp, times(1)).send(any(SimpleMailMessage.class));
        assertThat(jdbc.queryForObject("select verified_email from jauth_local_account", String.class))
                .isEqualTo(ADDRESS);
    }

    @Test
    void unavailableMailAndExpiredProofCannotCreateAnAccount() {
        var missing = registration(true, VERIFIED_EMAIL, false);
        assertThat(missing.settings().available()).isFalse();
        assertThat(missing.register("member", password, ADDRESS, BROWSER))
                .isEqualTo(LocalRegistration.Outcome.MAIL_UNAVAILABLE);
        var open = registration(true, VERIFIED_EMAIL, true);
        doThrow(new MailSendException("test SMTP error")).when(smtp).send(any(SimpleMailMessage.class));
        assertThat(open.register("member", password, ADDRESS, BROWSER))
                .isEqualTo(LocalRegistration.Outcome.MAIL_UNAVAILABLE);
        assertThat(jdbc.queryForObject("select count(*) from jauth_registration_pending", Integer.class))
                .isZero();
        assertThat(accountCount()).isZero();
    }

    @Test
    void proofFailsAfterItsValidityWindow() {
        var open = registration(true, VERIFIED_EMAIL, true);
        assertThat(open.register("member", password, ADDRESS, BROWSER))
                .isEqualTo(LocalRegistration.Outcome.VERIFICATION_SENT);
        String token = mailedToken();
        jdbc.update(
                "update jauth_registration_pending set expires_at = ?",
                OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1));
        assertThat(open.verify(token, BROWSER)).isEqualTo(LocalRegistration.Outcome.INVALID_VERIFICATION);
        assertThat(accountCount()).isZero();
    }

    @Test
    void onlyOneParallelVerificationCreatesAnAccount() throws Exception {
        var open = registration(true, VERIFIED_EMAIL, true);
        assertThat(open.register("member", password, ADDRESS, BROWSER))
                .isEqualTo(LocalRegistration.Outcome.VERIFICATION_SENT);
        String token = mailedToken();
        var start = new CyclicBarrier(2);
        try (var workers = parallelWorkers()) {
            var first = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return open.verify(token, BROWSER);
            });
            var second = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return open.verify(token, BROWSER);
            });
            assertThat(List.of(
                            first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                            second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(
                            LocalRegistration.Outcome.CREATED, LocalRegistration.Outcome.INVALID_VERIFICATION);
        }
        assertThat(accountCount()).isEqualTo(1);
    }

    @Test
    void bootstrapCreatesOnlyOneAuditedAdministratorAcrossInstances() throws Exception {
        Path firstFile = bootstrapFile("first-admin");
        Path secondFile = bootstrapFile("second-admin");
        var firstNode = new AdminBootstrap(jdbc, transactions, firstFile.toString(), "no-mail");
        var secondNode = new AdminBootstrap(jdbc, transactions, secondFile.toString(), "no-mail");
        var start = new CyclicBarrier(2);
        try (var workers = parallelWorkers()) {
            var first = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                firstNode.run(null);
                return null;
            });
            var second = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                secondNode.run(null);
                return null;
            });
            first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("select count(*) from jauth_local_account where is_admin", Integer.class))
                .isEqualTo(1);
        String account = jdbc.queryForObject("select id from jauth_local_account where is_admin", String.class);
        assertThat(jdbc.queryForList(
                        "select target_account_id from jauth_security_audit where event_type = ?",
                        String.class,
                        "admin.bootstrapped"))
                .containsExactly(account);
        jdbc.update("delete from jauth_local_account where is_admin");
        Files.delete(firstFile);
        firstNode.run(null);
        secondNode.run(null);
        assertThat(accountCount()).isZero();
    }

    private static ThreadPoolExecutor parallelWorkers() {
        return new ThreadPoolExecutor(
                2,
                2,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(2),
                Thread.ofPlatform().name("registration-test-", 0L).factory());
    }

    private LocalRegistration registration(boolean enabled, String policy, boolean configuredMail) {
        var signupPolicy = mock(SignupPolicy.class);
        when(signupPolicy.enabled(SignupPolicy.Kind.LOCAL)).thenReturn(enabled);
        when(signupPolicy.lockEnabled(SignupPolicy.Kind.LOCAL)).thenReturn(enabled);
        return registration(signupPolicy, policy, configuredMail);
    }

    private LocalRegistration registration(SignupPolicy signupPolicy, String policy, boolean configuredMail) {
        var beans = new DefaultListableBeanFactory();
        if (configuredMail) {
            beans.registerSingleton("smtp", smtp);
        }
        var properties = new AuthServerProperties(URI.create("http://localhost:5173"), scratch, null);
        var mail = new RegistrationMailer(beans.getBeanProvider(MailSender.class), properties, "auth@example.test");
        return new LocalRegistration(jdbc, transactions, passwords, mail, signupPolicy, policy);
    }

    private int accountCount() {
        Integer count = jdbc.queryForObject("select count(*) from jauth_local_account", Integer.class);
        return count == null ? 0 : count;
    }

    private String mailedToken() {
        var message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(smtp).send(message.capture());
        assertThat(message.getValue().getTo()).containsExactly(ADDRESS);
        String body = message.getValue().getText();
        String prefix = "http://localhost:5173/register/verify#token=";
        assertThat(body).contains(prefix);
        return body.lines()
                .filter(line -> line.startsWith(prefix))
                .findFirst()
                .orElseThrow()
                .substring(prefix.length());
    }

    private Path bootstrapFile(String username) throws Exception {
        Path file = scratch.resolve(username + ".properties");
        String bootstrapHash = new BCryptPasswordEncoder().encode(password);
        Files.writeString(file, "username=" + username + "\npasswordHash=" + bootstrapHash + "\n");
        return file;
    }
}
