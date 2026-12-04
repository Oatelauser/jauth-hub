package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.util.JSONObjectUtils;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.assertj.core.api.ThrowableAssert;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.json.JsonMapper;

class ProviderConfigurationIntegrationTest {

    private static final String ACTOR = "provider-admin";
    private static final String MEMBER = "ordinary-member";
    private static final String GITHUB = "github";
    private static final String GOOGLE = "google";
    private static final String OIDC = "oidc-company";
    private static final String CLIENT_ID = "fixture-client-id";
    private static final String ISSUER_PATH = "/company";
    private static final String DISCOVERY_PATH = ISSUER_PATH + "/.well-known/openid-configuration";
    private static final String POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";
    private static final int HTTP_OK = 200;
    private static final int HTTP_FOUND = 302;
    private static final int HTTP_UNAVAILABLE = 503;
    private static final long KEYTOOL_TIMEOUT = 30;

    @TempDir
    Path scratch;

    private JdbcTemplate jdbc;
    private JdbcTransactionManager transactions;
    private MfaSecrets secrets;
    private Flyway flyway;
    private boolean postgres;
    private final String credential = UUID.randomUUID().toString();

    @BeforeEach
    void migrate() {
        String url = System.getenv(POSTGRES_URL);
        postgres = url != null && url.startsWith("jdbc:postgresql:");
        DriverManagerDataSource source = postgres
                ? postgres(url)
                : new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        if (!postgres) {
            flyway = Flyway.configure()
                    .dataSource(source)
                    .locations("classpath:jauth/db/migration/h2")
                    .load();
        }
        flyway.migrate();
        jdbc = new JdbcTemplate(source);
        transactions = new JdbcTransactionManager(source);
        secrets = new MfaSecrets(new AuthServerProperties(URI.create("http://localhost:5173"), scratch, null), "");
        jdbc.update("""
                insert into jauth_local_account (id, username, enabled, is_admin) values (?, ?, true, true)
                """, ACTOR, ACTOR);
        jdbc.update("insert into jauth_local_account (id, username, enabled) values (?, ?, true)", MEMBER, MEMBER);
    }

    @AfterEach
    void close() {
        if (postgres) {
            flyway.clean();
        } else {
            jdbc.execute("shutdown");
        }
    }

    @Test
    void providerSecretsStayBoundToTheirProviderAndPurpose() {
        var store = store(new TrustedOidcDiscovery("", "", ""));
        var first = store.create(ACTOR, github(credential));
        assertThat(first.issuer()).isEqualTo("https://github.com");
        assertThat(first.endpoints().clientSecretPost()).isTrue();
        assertThat(store.list()).containsExactly(first);
        String sealed = jdbc.queryForObject(
                "select sealed_client_secret from jauth_upstream_provider where provider_id = ?", String.class, GITHUB);
        assertThat(sealed).doesNotContain(credential);
        var login = store.loginCredentials(GITHUB).orElseThrow();
        assertThat(login.clientSecret()).isEqualTo(credential);
        assertThat(login.toString()).doesNotContain(credential);
        String exported = JsonMapper.builder().build().writeValueAsString(login);
        assertThat(exported).doesNotContain("\"clientSecret\"", credential);
        assertThatThrownBy(() -> secrets.open("totp", GITHUB, sealed)).isInstanceOf(MfaUnavailableException.class);

        store.create(
                ACTOR,
                new UpstreamProviderStore.CreateDraft(
                        GOOGLE,
                        UpstreamProviderStore.Kind.GOOGLE,
                        "Google fixture",
                        null,
                        CLIENT_ID,
                        UUID.randomUUID().toString(),
                        true,
                        true));
        jdbc.update(
                "update jauth_upstream_provider set sealed_client_secret = ? where provider_id = ?", sealed, GOOGLE);
        assertReason(
                () -> store.loginCredentials(GOOGLE), UpstreamConfigurationException.Reason.CREDENTIALS_UNAVAILABLE);
    }

    @Test
    void mutationsRequireCurrentAdminAndExpectedVersionAndRecordNoSecret() {
        var store = store(new TrustedOidcDiscovery("", "", ""));
        assertReason(() -> store.create(MEMBER, github(credential)), UpstreamConfigurationException.Reason.FORBIDDEN);
        long version = store.create(ACTOR, github(credential)).version();
        assertReason(() -> store.create(ACTOR, github(credential)), UpstreamConfigurationException.Reason.CONFLICT);
        assertReason(
                () -> store.update(
                        ACTOR,
                        GITHUB,
                        version,
                        new UpstreamProviderStore.UpdateDraft("Updated", "other-client", null, true, false)),
                UpstreamConfigurationException.Reason.INVALID_INPUT);
        var updated = store.update(
                ACTOR, GITHUB, version, new UpstreamProviderStore.UpdateDraft("Updated", CLIENT_ID, null, true, false));
        assertThat(updated.issuer()).isEqualTo("https://github.com");
        assertThat(store.loginCredentials(GITHUB).orElseThrow().clientSecret()).isEqualTo(credential);
        assertReason(
                () -> store.setEnabled(ACTOR, GITHUB, version, false), UpstreamConfigurationException.Reason.CONFLICT);
        var disabled = store.setEnabled(ACTOR, GITHUB, updated.version(), false);
        assertThat(disabled.enabled()).isFalse();
        assertThat(store.loginCredentials(GITHUB)).isEmpty();
        assertThat(jdbc.queryForList(
                        "select event_type from jauth_security_audit where provider_id = ?", String.class, GITHUB))
                .containsExactlyInAnyOrder("provider.created", "provider.updated", "provider.disabled");
    }

    @Test
    void approvedIssuerNeedsMatchingMetadataAndTrustedCertificate() throws Exception {
        try (var fixture = new DiscoveryFixture(scratch)) {
            var client = fixture.discoverer("");
            var endpoints = client.discover(fixture.issuer());
            assertThat(endpoints.authorizationUri()).isEqualTo(URI.create(fixture.origin() + "/authorize"));
            assertThat(endpoints.tokenUri()).isEqualTo(URI.create(fixture.origin() + "/token"));
            assertThat(endpoints.clientSecretPost()).isTrue();

            assertReason(
                    () -> client.discover(fixture.origin() + "/another-realm"),
                    UpstreamConfigurationException.Reason.ISSUER_NOT_ALLOWED);
            assertThat(fixture.discoveryRequests).hasValue(1);
            var defaultTrust = new TrustedOidcDiscovery(fixture.issuer(), "", "");
            assertReason(
                    () -> defaultTrust.discover(fixture.issuer()),
                    UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);
            String unmatchedHost = fixture.issuer().replace("localhost", "127.0.0.1");
            var wrongHostname = new TrustedOidcDiscovery(unmatchedHost, "", fixture.certificate.toString());
            assertReason(
                    () -> wrongHostname.discover(unmatchedHost),
                    UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);

            fixture.metadata.put("issuer", fixture.origin());
            assertReason(
                    () -> client.discover(fixture.issuer()), UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
        }
    }

    @Test
    void rejectsEndpointsOutsideApprovedOriginsAndNeverFollowsRedirects() throws Exception {
        try (var fixture = new DiscoveryFixture(scratch)) {
            var client = fixture.discoverer("");
            String additional = "https://tokens.example.test";
            fixture.metadata.put("token_endpoint", additional + "/oauth/token");
            assertReason(
                    () -> client.discover(fixture.issuer()), UpstreamConfigurationException.Reason.ISSUER_NOT_ALLOWED);
            var allowed = fixture.discoverer(additional);
            assertThat(allowed.discover(fixture.issuer()).tokenUri().getHost()).isEqualTo("tokens.example.test");
            assertThatThrownBy(() -> allowed.requestFactory()
                            .createRequest(URI.create("http://localhost/token"), HttpMethod.POST))
                    .isInstanceOf(IOException.class);
            fixture.mode.set(HttpMode.REDIRECT);
            assertReason(
                    () -> allowed.discover(fixture.issuer()),
                    UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);
            assertThat(fixture.redirectRequests).hasValue(0);
        }
    }

    @Test
    void failedDiscoveryPreservesExistingProviderAndDisableWorksOffline() throws Exception {
        try (var fixture = new DiscoveryFixture(scratch)) {
            var store = store(fixture.discoverer(""));
            var created = store.create(
                    ACTOR,
                    new UpstreamProviderStore.CreateDraft(
                            OIDC,
                            UpstreamProviderStore.Kind.OIDC,
                            "Company",
                            fixture.issuer(),
                            CLIENT_ID,
                            credential,
                            true,
                            true));
            fixture.mode.set(HttpMode.UNAVAILABLE);
            assertReason(
                    () -> store.update(
                            ACTOR,
                            OIDC,
                            created.version(),
                            new UpstreamProviderStore.UpdateDraft("New label", CLIENT_ID, null, true, false)),
                    UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);
            assertThat(store.find(OIDC)).contains(created);
            var blocked = store(new TrustedOidcDiscovery("", "", ""));
            assertThat(blocked.enabledForLogin(created)).isFalse();
            assertThat(blocked.loginCredentials(OIDC)).isEmpty();
            var disabled = store.setEnabled(ACTOR, OIDC, created.version(), false);
            assertThat(disabled.enabled()).isFalse();
            assertThat(store.loginCredentials(OIDC)).isEmpty();
        }
    }

    private DriverManagerDataSource postgres(String url) {
        String schema = "provider_store_" + UUID.randomUUID().toString().replace("-", "");
        String separator = url.contains("?") ? "&" : "?";
        var source = new DriverManagerDataSource(
                url + separator + "currentSchema=" + schema,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        flyway = Flyway.configure()
                .dataSource(source)
                .locations("classpath:jauth/db/migration/postgresql")
                .schemas(schema)
                .defaultSchema(schema)
                .cleanDisabled(false)
                .load();
        return source;
    }

    private UpstreamProviderStore store(TrustedOidcDiscovery discovery) {
        return new UpstreamProviderStore(jdbc, transactions, secrets, discovery, new SecurityAudit(jdbc, 180));
    }

    private static UpstreamProviderStore.CreateDraft github(String secret) {
        return new UpstreamProviderStore.CreateDraft(
                GITHUB, UpstreamProviderStore.Kind.GITHUB, "GitHub fixture", null, CLIENT_ID, secret, true, false);
    }

    private static void assertReason(
            ThrowableAssert.ThrowingCallable action, UpstreamConfigurationException.Reason expected) {
        assertThatThrownBy(action)
                .isInstanceOfSatisfying(
                        UpstreamConfigurationException.class,
                        exception -> assertThat(exception.reason()).isEqualTo(expected));
    }

    private enum HttpMode {
        /** Serve the fixture metadata. */
        METADATA,
        /** Simulate a redirect to a different HTTP resource. */
        REDIRECT,
        /** Simulate a temporarily failed upstream endpoint. */
        UNAVAILABLE
    }

    static final class DiscoveryFixture implements AutoCloseable {
        private final Map<String, Object> metadata = new ConcurrentHashMap<>(10);
        private final AtomicReference<HttpMode> mode = new AtomicReference<>(HttpMode.METADATA);
        private final AtomicInteger discoveryRequests = new AtomicInteger();
        private final AtomicInteger redirectRequests = new AtomicInteger();
        private final Path certificate;
        private final HttpsServer server;

        DiscoveryFixture(Path directory) throws Exception {
            Path keyStore = directory.resolve("provider-test.p12");
            certificate = directory.resolve("provider-test.pem");
            String password = UUID.randomUUID().toString();
            keytool(List.of(
                    "-genkeypair",
                    "-alias",
                    "oidc-fixture",
                    "-keyalg",
                    "RSA",
                    "-dname",
                    "CN=localhost",
                    "-ext",
                    "SAN=dns:localhost",
                    "-validity",
                    "2",
                    "-storetype",
                    "PKCS12",
                    "-keystore",
                    keyStore.toString(),
                    "-storepass",
                    password));
            keytool(List.of(
                    "-exportcert",
                    "-rfc",
                    "-alias",
                    "oidc-fixture",
                    "-keystore",
                    keyStore.toString(),
                    "-storepass",
                    password,
                    "-file",
                    certificate.toString()));
            SSLContext tls = serverTls(keyStore, password);
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(tls));
            metadata.put("issuer", issuer());
            metadata.put("authorization_endpoint", origin() + "/authorize");
            metadata.put("token_endpoint", origin() + "/token");
            metadata.put("jwks_uri", origin() + "/jwks");
            metadata.put("userinfo_endpoint", origin() + "/userinfo");
            metadata.put("response_types_supported", List.of("code"));
            metadata.put("id_token_signing_alg_values_supported", List.of("RS256"));
            metadata.put("token_endpoint_auth_methods_supported", List.of("client_secret_post"));
            metadata.put("code_challenge_methods_supported", List.of("S256"));
            server.createContext(DISCOVERY_PATH, exchange -> metadata((HttpsExchange) exchange));
            server.createContext("/unexpected", exchange -> {
                redirectRequests.incrementAndGet();
                respond((HttpsExchange) exchange, HTTP_OK, metadata);
            });
            server.start();
        }

        TrustedOidcDiscovery discoverer(String additional) {
            return new TrustedOidcDiscovery(issuer(), additional, certificate.toString());
        }

        String origin() {
            return "https://localhost:" + server.getAddress().getPort();
        }

        String issuer() {
            return origin() + ISSUER_PATH;
        }

        Path certificate() {
            return certificate;
        }

        void serve(String endpoint, HttpHandler handler) {
            server.createContext(endpoint, handler);
        }

        private void metadata(HttpsExchange exchange) throws IOException {
            discoveryRequests.incrementAndGet();
            HttpMode current = mode.get();
            int status = switch (current) {
                case METADATA -> HTTP_OK;
                case REDIRECT -> {
                    exchange.getResponseHeaders().set("Location", origin() + "/unexpected");
                    yield HTTP_FOUND;
                }
                case UNAVAILABLE -> HTTP_UNAVAILABLE;
                default -> throw new IllegalStateException("Unknown provider fixture mode");
            };
            respond(exchange, status, current == HttpMode.METADATA ? metadata : Map.of());
        }

        private static void respond(HttpsExchange exchange, int status, Map<String, Object> body) throws IOException {
            try (exchange) {
                byte[] response = JSONObjectUtils.toJSONString(body).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
        }

        private static SSLContext serverTls(Path keyStoreFile, String password) throws Exception {
            var keyStore = KeyStore.getInstance("PKCS12");
            try (var input = Files.newInputStream(keyStoreFile)) {
                keyStore.load(input, password.toCharArray());
            }
            var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(keyStore, password.toCharArray());
            var tls = SSLContext.getInstance("TLS");
            tls.init(keys.getKeyManagers(), null, null);
            return tls;
        }

        private static void keytool(List<String> args) throws Exception {
            var command = new ArrayList<String>(args.size() + 1);
            command.add(
                    Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
            command.addAll(args);
            var process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            try {
                assertThat(process.waitFor(KEYTOOL_TIMEOUT, TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).isZero();
            } finally {
                process.destroyForcibly();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
