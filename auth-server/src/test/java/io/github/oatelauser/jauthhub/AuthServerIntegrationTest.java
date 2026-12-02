package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.util.JSONObjectUtils;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.management.MBeanServer;
import javax.management.ObjectName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

class AuthServerIntegrationTest {

    private static final String LOCAL_ISSUER = "http://localhost:5173";
    private static final String SESSION_ATTRIBUTE = "baseline-marker";
    private static final String SESSION_VALUE = "created-before-restart";
    private static final String DISCOVERY = "/.well-known/openid-configuration";
    private static final String JWKS = "/oauth2/jwks";
    private static final String READINESS = "/actuator/health/readiness";
    private static final String BRANDING = "/api/session/branding";
    private static final String TEST_POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";

    @TempDir
    private Path dataDir;

    @Test
    void exposesMetricsOverLocalJmxWhenEnabled() throws Exception {
        try (var http = HttpClient.newHttpClient();
                var server = start("--JAUTH_JMX_METRICS=true")) {
            var name = new ObjectName("org.springframework.boot:type=Endpoint,name=Metrics,*");
            assertThat(server.getBean(MBeanServer.class).queryNames(name, null)).hasSize(1);
            assertThat(get(http, server, "/actuator/metrics").statusCode()).isEqualTo(403);
        }
    }

    @Test
    void exposesConfiguredBrandingAndItsSameOriginImageWithoutLogin() throws Exception {
        byte[] png = Base64.getDecoder()
                .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aWKgAAAAASUVORK5CYII=");
        Path file = Files.write(dataDir.resolve("brand.png"), png);
        try (var http = HttpClient.newHttpClient();
                var server = start(
                        "--JAUTH_BRAND_NAME=星桥账号", "--JAUTH_BRAND_ACCENT=#F0C44A", "--JAUTH_BRAND_LOGO_FILE=" + file)) {
            var profile = getJson(http, server, BRANDING);
            assertThat(profile)
                    .containsEntry("name", "星桥账号")
                    .containsEntry("accent", "#f0c44a")
                    .containsEntry("logoPath", BRANDING + "/logo");
            URI image = URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + BRANDING + "/logo");
            var result =
                    http.send(HttpRequest.newBuilder(image).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.headers().firstValue("Content-Type")).contains("image/png");
            assertThat(result.body()).isEqualTo(png);
        }
    }

    @Test
    void publishesConfiguredDiscoveryAndStablePublicKeyAndRestoresSessionsAfterRestart() throws Exception {
        String sessionId;
        JWK firstKey;
        try (var http = HttpClient.newHttpClient();
                var server = start()) {
            var metadata = getJson(http, server, DISCOVERY);
            assertThat(metadata)
                    .containsEntry("issuer", LOCAL_ISSUER)
                    .containsEntry("jwks_uri", LOCAL_ISSUER + JWKS)
                    .containsEntry("authorization_endpoint", LOCAL_ISSUER + "/oauth2/authorize")
                    .containsEntry("token_endpoint", LOCAL_ISSUER + "/oauth2/token");
            assertThat(getJson(http, server, READINESS)).containsEntry("status", "UP");
            assertThat(getJson(http, server, BRANDING)).containsEntry("name", "JAuth Hub");
            assertThat(get(http, server, BRANDING + "/logo").statusCode()).isEqualTo(404);

            firstKey = publicKey(http, server);
            sessionId = persistSession(server.getBean(JdbcIndexedSessionRepository.class));
            assertThat(get(http, server, "/api/account").statusCode()).isEqualTo(403);
        }
        assertThat(dataDir.resolve("jauth.mv.db")).isRegularFile();
        assertThat(dataDir.resolve("signing-key.pem")).isRegularFile();

        try (var http = HttpClient.newHttpClient();
                var server = start()) {
            assertThat(publicKey(http, server)).isEqualTo(firstKey);
            assertStoredSession(server.getBean(JdbcIndexedSessionRepository.class), sessionId);
        }
    }

    @Test
    void configuredEncoderSignsWithTheActiveKeyWhenTheEndpointContainsTwoPublicKeys() throws Exception {
        var first = mountedKey("current");
        var next = mountedKey("next");
        Path command = dataDir.resolve("stage.properties");
        Files.writeString(command, "operationId=" + UUID.randomUUID() + "\naction=stage\nkeyFile=next.pem\n");
        try (var http = HttpClient.newHttpClient();
                var server = start(
                        "--jauth.signing.key-directory=" + dataDir,
                        "--jauth.signing-key-file=" + first,
                        "--jauth.signing.operation-file=" + command)) {
            var response = get(http, server, JWKS);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Cache-Control")).contains("max-age=300, public");
            var keys = JWKSet.parse(response.body()).getKeys();
            String firstKid = SigningKeys.loadMounted(first).getKeyID();
            assertThat(keys)
                    .noneMatch(JWK::isPrivate)
                    .extracting(JWK::getKeyID)
                    .containsExactlyInAnyOrder(
                            firstKid, SigningKeys.loadMounted(next).getKeyID());

            Instant now = Instant.now();
            var claims = JwtClaimsSet.builder()
                    .issuer(LOCAL_ISSUER)
                    .subject("fixture-subject")
                    .issuedAt(now)
                    .expiresAt(now.plus(SigningKeyProperties.ID_TOKEN_LIFETIME))
                    .build();
            var jwt = server.getBean(JwtEncoder.class)
                    .encode(JwtEncoderParameters.from(
                            JwsHeader.with(SignatureAlgorithm.RS256).build(), claims));
            assertThat(jwt.getHeaders()).containsEntry("kid", firstKid);
            assertThat(server.getBean(JwtDecoder.class)
                            .decode(jwt.getTokenValue())
                            .getSubject())
                    .isEqualTo("fixture-subject");
        }
    }

    @Test
    void explicitPostgresConnectionFailureAbortsInsteadOfCreatingH2Database() {
        assertThatThrownBy(() -> {
                    try (var server = start(
                            "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/jauth?connectTimeout=1",
                            "--spring.datasource.hikari.connection-timeout=500",
                            "--spring.datasource.hikari.initialization-fail-timeout=500")) {
                        assertThat(server.isActive()).isFalse();
                    }
                })
                .hasStackTraceContaining("org.postgresql.util.PSQLException");
        assertThat(dataDir.resolve("jauth.mv.db")).doesNotExist();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = TEST_POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void migratesExplicitPostgresAndUsesItsSessionStore() throws Exception {
        try (var http = HttpClient.newHttpClient();
                var server = start(
                        "--spring.datasource.url=" + System.getenv(TEST_POSTGRES_URL),
                        "--spring.datasource.username=" + System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                        "--spring.datasource.password=" + System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"))) {
            assertThat(getJson(http, server, READINESS)).containsEntry("status", "UP");
            JdbcIndexedSessionRepository sessions = server.getBean(JdbcIndexedSessionRepository.class);
            String sessionId = persistSession(sessions);
            try {
                assertStoredSession(sessions, sessionId);
            } finally {
                sessions.deleteById(sessionId);
            }
        }
        assertThat(dataDir.resolve("jauth.mv.db")).doesNotExist();
    }

    private ServletWebServerApplicationContext start(String... overrides) {
        var args = new ArrayList<>(List.of(
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--jauth.data-dir=" + dataDir.toAbsolutePath().toString().replace('\\', '/'),
                "--jauth.issuer=" + LOCAL_ISSUER,
                "--jauth.signing-key-file=",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.datasource.url=jdbc:h2:file:"
                        + dataDir.toAbsolutePath().toString().replace('\\', '/') + "/jauth",
                "--spring.main.banner-mode=off"));
        // Boot retains the first repeated command-line value. Remove defaults before adding test overrides.
        for (String override : overrides) {
            String name = override.substring(0, override.indexOf('=') + 1);
            args.removeIf(argument -> argument.startsWith(name));
            args.add(override);
        }
        return (ServletWebServerApplicationContext)
                SpringApplication.run(AuthServerApplication.class, args.toArray(String[]::new));
    }

    private HttpResponse<String> get(HttpClient http, ServletWebServerApplicationContext server, String resource)
            throws Exception {
        URI url = URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + resource);
        var request = HttpRequest.newBuilder(url)
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, Object> getJson(HttpClient http, ServletWebServerApplicationContext server, String resource)
            throws Exception {
        var response = get(http, server, resource);
        assertThat(response.statusCode()).isEqualTo(200);
        return JSONObjectUtils.parse(response.body());
    }

    private JWK publicKey(HttpClient http, ServletWebServerApplicationContext server) throws Exception {
        var response = get(http, server, JWKS);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("max-age=300, public");
        List<JWK> keys = JWKSet.parse(response.body()).getKeys();
        assertThat(keys).singleElement().satisfies(key -> {
            assertThat(key.getKeyID()).isNotBlank();
            assertThat(key.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
            assertThat(key.isPrivate()).isFalse();
        });
        return keys.getFirst();
    }

    private Path mountedKey(String name) throws Exception {
        Path generated = dataDir.resolve(name);
        SigningKeys.load(new AuthServerProperties(URI.create(LOCAL_ISSUER), generated, ""));
        return Files.move(generated.resolve("signing-key.pem"), dataDir.resolve(name + ".pem"));
    }

    private <S extends Session> String persistSession(SessionRepository<S> repository) {
        S session = repository.createSession();
        session.setAttribute(SESSION_ATTRIBUTE, SESSION_VALUE);
        repository.save(session);
        return session.getId();
    }

    private <S extends Session> void assertStoredSession(SessionRepository<S> repository, String id) {
        S session = repository.findById(id);
        assertThat(session).isNotNull();
        assertThat(session.<String>getAttribute(SESSION_ATTRIBUTE)).isEqualTo(SESSION_VALUE);
    }
}
