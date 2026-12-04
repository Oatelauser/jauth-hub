package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtEncodingException;

class SigningKeyLifecycleIntegrationTest {

    private static final URI ISSUER = URI.create("http://localhost:5173");
    private static final Duration INTERVAL = Duration.ofDays(90);
    private static final String POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";
    private static final long TIMEOUT_SECONDS = 10;

    @TempDir
    Path directory;

    private final TestClock clock = new TestClock(new AtomicReference<>(Instant.parse("2026-12-02T00:00:00Z")));

    @Test
    void h2CoordinatesTwoSignersThroughStagingRotationAndCompromise() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure()
                .dataSource(source)
                .locations("classpath:jauth/db/migration/h2")
                .load()
                .migrate();
        lifecycle(source);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void postgresCoordinatesTwoSignersThroughStagingRotationAndCompromise() throws Exception {
        String address = System.getenv(POSTGRES_URL);
        String separator = address.contains("?") ? "&" : "?";
        String schema = "jauth_signing_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(
                address + separator + "currentSchema=" + schema,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        var database = Flyway.configure()
                .dataSource(source)
                .schemas(schema)
                .locations("classpath:jauth/db/migration/postgresql")
                .cleanDisabled(false)
                .load();
        try {
            database.migrate();
            lifecycle(source);
        } finally {
            database.clean();
        }
    }

    private void lifecycle(DriverManagerDataSource source) throws Exception {
        Path first = mountedPem("first.pem");
        Path next = mountedPem("next.pem");
        Path emergency = mountedPem("emergency.pem");
        String firstKid = SigningKeys.loadMounted(first).getKeyID();
        String nextKid = SigningKeys.loadMounted(next).getKeyID();
        String emergencyKid = SigningKeys.loadMounted(emergency).getKeyID();
        var fixed = fixedNode(source, first);
        var nodeA = node(source, first, null);
        var nodeB = node(source, null, null);
        assertThatThrownBy(() -> sign(fixed)).isInstanceOf(JwtEncodingException.class);
        assertThat(fixed.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(keys(nodeA)).containsExactly(firstKid);
        assertThat(keys(nodeB)).containsExactly(firstKid);

        clock.advance(INTERVAL);
        nodeA.rotateIfDue();
        assertThat(nodeA.health().getStatus()).isEqualTo(Status.UP);
        assertThat(nodeA.health().getDetails()).containsEntry("rotationOverdue", true);
        assertThat(kid(sign(nodeA))).isEqualTo(firstKid);
        Path stage = operation("stage", next, "");
        node(source, null, stage);
        node(source, null, stage);
        assertThat(keys(nodeA)).containsExactly(firstKid, nextKid);
        assertThat(keys(nodeB)).containsExactly(firstKid, nextKid);
        nodeB.rotateIfDue();
        assertThat(kid(sign(nodeB))).isEqualTo(firstKid);
        clock.advance(SigningKeyProperties.JWKS_CACHE);
        Jwt prior = sign(nodeA);
        rotateTogether(nodeA, nodeB);
        assertThat(kid(sign(nodeA))).isEqualTo(nextKid);
        Jwt current = sign(nodeB);
        assertThat(kid(current)).isEqualTo(nextKid);
        assertValidSignature(prior, nodeB.publishedKeys());
        assertValidSignature(current, nodeA.publishedKeys());
        assertAudit(source, "signing.staged", nextKid);
        assertAudit(source, "signing.activated", nextKid);

        var cachedVerifier = nodeA.publishedKeys();
        node(source, null, operation("retire", emergency, nextKid));
        assertThat(keys(nodeA)).containsExactly(firstKid, emergencyKid);
        assertThat(keys(nodeB)).containsExactly(firstKid, emergencyKid);
        assertValidSignature(current, cachedVerifier);
        assertValidSignature(sign(nodeA), nodeB.publishedKeys());
        assertThat(kid(sign(nodeB))).isEqualTo(emergencyKid);
        assertAudit(source, "signing.compromised", nextKid);
        assertMountMismatchFailsClosed(nodeA, nodeB, emergency, first, emergencyKid);

        clock.advance(SigningKeyProperties.RETIREMENT_WINDOW.minusSeconds(1));
        assertThat(keys(nodeA)).containsExactly(firstKid, emergencyKid);
        clock.advance(Duration.ofSeconds(1));
        assertThat(keys(nodeB)).containsExactly(emergencyKid);
        assertThat(new JdbcTemplate(source).queryForList("select public_jwk from jauth_signing_key", String.class))
                .allMatch(json -> !json.contains("\"d\""));
    }

    private void assertMountMismatchFailsClosed(
            SigningKeyLifecycle nodeA, SigningKeyLifecycle nodeB, Path active, Path foreignKey, String activeKid)
            throws IOException {
        Path suspended = Files.move(active, directory.resolve("withheld.pem"));
        try {
            assertThat(nodeA.health().getStatus()).isEqualTo(Status.DOWN);
            assertThatThrownBy(() -> sign(nodeB)).isInstanceOf(JwtEncodingException.class);
            assertThat(keys(nodeA)).contains(activeKid);
            Files.copy(foreignKey, active);
            assertThatThrownBy(() -> sign(nodeA)).isInstanceOf(JwtEncodingException.class);
        } finally {
            Files.deleteIfExists(active);
            Files.move(suspended, active);
        }
        assertThat(kid(sign(nodeA))).isEqualTo(activeKid);
    }

    private static void rotateTogether(SigningKeyLifecycle nodeA, SigningKeyLifecycle nodeB) {
        CompletableFuture.allOf(
                        CompletableFuture.runAsync(nodeA::rotateIfDue), CompletableFuture.runAsync(nodeB::rotateIfDue))
                .orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .join();
    }

    private static void assertAudit(DriverManagerDataSource source, String type, String kid) {
        assertThat(new JdbcTemplate(source).queryForList("""
                select signing_kid from jauth_security_audit where event_type = ? and signing_kid = ?
                """, String.class, type, kid))
                .containsExactly(kid);
    }

    private static void assertValidSignature(Jwt jwt, JWKSet published) throws Exception {
        var signature = SignedJWT.parse(jwt.getTokenValue());
        assertThat(signature.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        var publicKey = (RSAKey) published.getKeyByKeyId(kid(jwt));
        assertThat(publicKey).isNotNull();
        assertThat(signature.verify(new RSASSAVerifier(publicKey))).isTrue();
    }

    private static List<String> keys(SigningKeyLifecycle lifecycle) {
        var publicKeys = lifecycle.publishedKeys().getKeys();
        assertThat(publicKeys).noneMatch(JWK::isPrivate);
        return publicKeys.stream().map(JWK::getKeyID).toList();
    }

    private Jwt sign(SigningKeyLifecycle lifecycle) {
        var claims = JwtClaimsSet.builder()
                .issuer(ISSUER.toString())
                .subject("fixture-subject")
                .issuedAt(clock.instant())
                .expiresAt(clock.instant().plus(SigningKeyProperties.ID_TOKEN_LIFETIME))
                .build();
        return lifecycle.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).build(), claims));
    }

    private static String kid(Jwt jwt) {
        return (String) jwt.getHeaders().get("kid");
    }

    private Path mountedPem(String name) throws IOException {
        Path generated = directory.resolve("generate-" + name);
        SigningKeys.load(new AuthServerProperties(ISSUER, generated, ""));
        return Files.move(generated.resolve("signing-key.pem"), directory.resolve(name));
    }

    private Path operation(String action, Path key, String compromised) throws IOException {
        Path file = directory.resolve(UUID.randomUUID() + ".properties");
        Files.writeString(
                file,
                "operationId=%s%naction=%s%nkeyFile=%s%ncompromisedKid=%s%n"
                        .formatted(UUID.randomUUID(), action, key.getFileName(), compromised));
        return file;
    }

    private SigningKeyLifecycle node(DriverManagerDataSource source, Path initial, Path operation) {
        String path = initial == null ? "" : initial.toString();
        String command = operation == null ? "" : operation.toString();
        return new SigningKeyLifecycle(
                new AuthServerProperties(ISSUER, directory, path),
                new SigningKeyProperties(directory.toString(), command, INTERVAL),
                new SigningKeyStore(new JdbcTemplate(source)),
                new JdbcTransactionManager(source),
                clock);
    }

    private SigningKeyLifecycle fixedNode(DriverManagerDataSource source, Path initial) {
        return new SigningKeyLifecycle(
                new AuthServerProperties(ISSUER, directory, initial.toString()),
                new SigningKeyProperties("", "", INTERVAL),
                new SigningKeyStore(new JdbcTemplate(source)),
                new JdbcTransactionManager(source),
                clock);
    }

    private static final class TestClock extends Clock {
        private final AtomicReference<Instant> current;
        private final ZoneId zone;

        private TestClock(AtomicReference<Instant> current) {
            this(current, ZoneOffset.UTC);
        }

        private TestClock(AtomicReference<Instant> current, ZoneId zone) {
            this.current = current;
            this.zone = zone;
        }

        private void advance(Duration elapsed) {
            current.updateAndGet(instant -> instant.plus(elapsed));
        }

        @Override
        public Instant instant() {
            return current.get();
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId target) {
            return new TestClock(current, target);
        }
    }
}
