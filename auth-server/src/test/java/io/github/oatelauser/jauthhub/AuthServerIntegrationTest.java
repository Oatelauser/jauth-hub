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
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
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
    private static final String TEST_POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";

    @TempDir
    private Path dataDir;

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
        List<JWK> keys = JWKSet.parse(response.body()).getKeys();
        assertThat(keys).singleElement().satisfies(key -> {
            assertThat(key.getKeyID()).isNotBlank();
            assertThat(key.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
            assertThat(key.isPrivate()).isFalse();
        });
        return keys.getFirst();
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
