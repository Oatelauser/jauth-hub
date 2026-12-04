package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class MfaCredentialsIntegrationTest {

    private static final long INITIAL_TIME = 1_800_000_000L;
    private static final long INITIAL_VERSION = 0;
    private static final long NEXT_VERSION = 1;
    private static final long STEP_SECONDS = 30;
    private static final long ATTEMPT_WINDOW_SECONDS = 300;
    private static final long TIMEOUT_SECONDS = 10L;
    private static final int ATTEMPT_LIMIT = 10;
    private static final String ENROLLMENT_PURPOSE = "enrollment-v1";
    private static final String INVALID_CODE = "invalid";
    private static final String USERNAME = "local-user";

    @TempDir
    Path directory;

    private final AttemptClock clock = new AttemptClock(Instant.ofEpochSecond(INITIAL_TIME), ZoneOffset.UTC);
    private final String databaseUrl = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    private final String accountId = UUID.randomUUID().toString();

    @Test
    void generatesSixDigitCodesUsingPublishedRfcVectors() {
        byte[] seed = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertThat(TotpCodes.forStep(seed, 59L / STEP_SECONDS)).isEqualTo("287082");
        assertThat(TotpCodes.forStep(seed, 20_000_000_000L / STEP_SECONDS)).isEqualTo("353130");
        assertThat(TotpCodes.authenticatorSecret(seed)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    }

    @Test
    void encryptsSeedAndAcceptsOnlyOneUseOfEachStep() {
        try (var context = database()) {
            var service = context.getBean(MfaCredentials.class);
            var secrets = context.getBean(MfaSecrets.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            var pending = service.newEnrollment(accountId, USERNAME);

            assertThat(pending.secret()).matches("[A-Z2-7]{32}");
            assertThat(pending.uri())
                    .startsWith("otpauth://totp/JAuth%20Hub:local-user?")
                    .contains(
                            "secret=" + pending.secret(),
                            "issuer=JAuth%20Hub",
                            "algorithm=SHA1",
                            "digits=6",
                            "period=30");
            assertThat(pending.enrollmentKey()).doesNotContain(pending.secret());
            assertThat(pending.toString()).doesNotContain(pending.secret(), pending.enrollmentKey());
            assertThatThrownBy(() ->
                            secrets.open(ENROLLMENT_PURPOSE, UUID.randomUUID().toString(), pending.enrollmentKey()))
                    .isInstanceOf(MfaUnavailableException.class);
            assertThatThrownBy(() -> secrets.open("configured-v1", accountId, pending.enrollmentKey()))
                    .isInstanceOf(MfaUnavailableException.class);
            assertThat(service.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), INVALID_CODE))
                    .isEmpty();
            assertThat(service.enrolled(accountId)).isFalse();

            byte[] seed = openSeed(secrets, pending);
            accountUsesFirstEnrollment(service, pending, seed);
            assertThat(jdbc.queryForObject("select encrypted_secret from jauth_mfa_credential", String.class))
                    .doesNotContain(pending.secret(), pending.enrollmentKey());
            assertThat(Files.isRegularFile(directory.resolve("mfa-key.base64"))).isTrue();
            clock.advance(3 * STEP_SECONDS);
            String fresh = code(seed, 0);
            assertThat(service.verify(accountId, INITIAL_VERSION, fresh, false)).isTrue();
            assertThat(service.verify(accountId, INITIAL_VERSION, fresh, false)).isFalse();
            assertThat(service.verify(accountId, INITIAL_VERSION, INVALID_CODE, false))
                    .isFalse();
            jdbc.update("update jauth_local_account set enabled = false where id = ?", accountId);
            assertThat(service.verify(accountId, INITIAL_VERSION, code(seed, 1), false))
                    .isFalse();
        }
    }

    @Test
    void recoveryCodeCanBeConsumedOnlyOnceAcrossInstances() {
        try (var context = database();
                var peer = connect()) {
            var service = context.getBean(MfaCredentials.class);
            var peerService = peer.getBean(MfaCredentials.class);
            var pending = service.newEnrollment(accountId, USERNAME);
            var codes = service.enroll(
                    accountId,
                    INITIAL_VERSION,
                    pending.enrollmentKey(),
                    code(openSeed(context.getBean(MfaSecrets.class), pending), 0));
            assertThat(codes).hasSize(10).doesNotHaveDuplicates().allMatch(code -> code.matches("[A-Za-z0-9_-]{22}"));
            var digests = context.getBean(JdbcTemplate.class)
                    .queryForList("select code_digest from jauth_mfa_recovery_code", String.class);
            assertThat(digests).hasSize(10).allMatch(digest -> digest.matches("[a-f0-9]{64}"));
            assertThat(digests).doesNotContainAnyElementsOf(codes);

            var start = new CyclicBarrier(2);
            var first = attempt(start, service, codes.getFirst());
            var second = attempt(start, peerService, codes.getFirst());
            assertThat(List.of(first.join(), second.join())).containsExactlyInAnyOrder(true, false);
            assertThat(peerService.verify(accountId, INITIAL_VERSION, codes.get(1), true))
                    .isTrue();
        }
    }

    @Test
    void sharedBudgetCountsInvalidEnrollmentAndVerificationAttempts() {
        try (var context = database();
                var peer = connect()) {
            var service = context.getBean(MfaCredentials.class);
            var peerService = peer.getBean(MfaCredentials.class);
            var pending = service.newEnrollment(accountId, USERNAME);
            byte[] seed = openSeed(context.getBean(MfaSecrets.class), pending);
            assertThat(service.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), INVALID_CODE))
                    .isEmpty();
            for (int index = 1; index < ATTEMPT_LIMIT; index++) {
                assertThat(peerService.verify(accountId, INITIAL_VERSION, INVALID_CODE, true))
                        .isFalse();
            }
            assertThatThrownBy(() -> service.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), code(seed, 0)))
                    .isInstanceOf(MfaCredentials.RateLimitedException.class);
            clock.advance(ATTEMPT_WINDOW_SECONDS);
            assertThat(peerService.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), code(seed, 0)))
                    .hasSize(10);
        }
    }

    @Test
    void olderMfaInteractionCannotWriteAfterAccountRevocation() {
        try (var context = database()) {
            var service = context.getBean(MfaCredentials.class);
            var pending = service.newEnrollment(accountId, USERNAME);
            byte[] seed = openSeed(context.getBean(MfaSecrets.class), pending);
            String initialCode = code(seed, 0);
            context.getBean(JdbcTemplate.class)
                    .update(
                            "update jauth_local_account set security_version = ? where id = ?",
                            NEXT_VERSION,
                            accountId);

            assertThat(service.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), initialCode))
                    .isEmpty();
            var current = service.newEnrollment(accountId, USERNAME);
            String currentCode = code(openSeed(context.getBean(MfaSecrets.class), current), 0);
            var codes = service.enroll(accountId, NEXT_VERSION, current.enrollmentKey(), currentCode);
            String recoveryCode = codes.getFirst();
            assertThat(service.verify(accountId, INITIAL_VERSION, recoveryCode, true))
                    .isFalse();
            assertThat(service.verify(accountId, NEXT_VERSION, recoveryCode, true))
                    .isTrue();
        }
    }

    @Test
    void httpsIssuerRequiresMountedKeyOnlyWhenMfaIsUsed() {
        var properties = new AuthServerProperties(URI.create("https://auth.example.org"), directory, "");
        var secrets = new MfaSecrets(properties, "");
        assertThatThrownBy(() -> secrets.seal(ENROLLMENT_PURPOSE, accountId, secrets.newTotpSecret()))
                .isInstanceOf(MfaUnavailableException.class)
                .hasMessageContaining("JAUTH_MFA_KEY_FILE");
        assertThat(directory.resolve("mfa-key.base64")).doesNotExist();
    }

    private void accountUsesFirstEnrollment(MfaCredentials service, MfaCredentials.Enrollment pending, byte[] seed) {
        String current = code(seed, 0);
        assertThat(service.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), current))
                .hasSize(10);
        assertThat(service.enrolled(accountId)).isTrue();
        assertThat(service.enroll(accountId, INITIAL_VERSION, pending.enrollmentKey(), current))
                .isEmpty();
        assertThat(service.verify(accountId, INITIAL_VERSION, current, false)).isFalse();
    }

    private CompletableFuture<Boolean> attempt(CyclicBarrier ready, MfaCredentials service, String code) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Fixture interrupted", ex);
            } catch (BrokenBarrierException | TimeoutException ex) {
                throw new IllegalStateException("Fixture barrier failed", ex);
            }
            return service.verify(accountId, INITIAL_VERSION, code, true);
        });
    }

    private byte[] openSeed(MfaSecrets secrets, MfaCredentials.Enrollment pending) {
        return secrets.open(ENROLLMENT_PURPOSE, accountId, pending.enrollmentKey());
    }

    private String code(byte[] seed, long offset) {
        return TotpCodes.forStep(seed, clock.instant().getEpochSecond() / STEP_SECONDS + offset);
    }

    private AnnotationConfigApplicationContext database() {
        var context = connect();
        try {
            Flyway.configure()
                    .dataSource(context.getBean(DriverManagerDataSource.class))
                    .locations("classpath:jauth/db/migration/h2")
                    .load()
                    .migrate();
            context.getBean(JdbcTemplate.class)
                    .update(
                            "insert into jauth_local_account (id, username, enabled) values (?, ?, true)",
                            accountId,
                            USERNAME);
            return context;
        } catch (RuntimeException ex) {
            context.close();
            throw ex;
        }
    }

    private AnnotationConfigApplicationContext connect() {
        var source = new DriverManagerDataSource(databaseUrl, "sa", "");
        var context = new AnnotationConfigApplicationContext();
        var properties = new AuthServerProperties(URI.create("http://localhost:5173"), directory, "");
        context.register(TransactionConfiguration.class);
        context.registerBean(DriverManagerDataSource.class, () -> source);
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(source));
        context.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(source));
        context.registerBean(MfaSecrets.class, () -> new MfaSecrets(properties, ""));
        context.registerBean(
                MfaCredentials.class,
                () -> new MfaCredentials(
                        context.getBean(JdbcTemplate.class),
                        context.getBean(MfaSecrets.class),
                        HostAccountTestSupport.localAuthority(context.getBean(JdbcTemplate.class)),
                        clock));
        context.refresh();
        return context;
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionConfiguration {}

    private static final class AttemptClock extends Clock {
        private final AtomicReference<Instant> value;
        private final ZoneId zone;

        AttemptClock(Instant start, ZoneId zone) {
            this(new AtomicReference<>(start), zone);
        }

        private AttemptClock(AtomicReference<Instant> value, ZoneId zone) {
            this.value = value;
            this.zone = zone;
        }

        void advance(long seconds) {
            value.updateAndGet(current -> current.plusSeconds(seconds));
        }

        @Override
        public Instant instant() {
            return value.get();
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId target) {
            return new AttemptClock(value, target);
        }
    }
}
