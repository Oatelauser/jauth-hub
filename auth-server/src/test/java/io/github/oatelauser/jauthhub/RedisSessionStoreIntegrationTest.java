package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.util.JSONObjectUtils;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.session.data.redis.RedisSessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

class RedisSessionStoreIntegrationTest {

    private static final String TEST_REDIS = "JAUTH_TEST_REDIS_URL";
    private static final String TEST_POSTGRES = "JAUTH_TEST_POSTGRES_URL";
    private static final String POSTGRES_URL_SCHEME = "jdbc:postgresql:";
    private static final String REDISS_URL_PREFIX = "rediss://";
    private static final String READINESS = "/actuator/health/readiness";
    private static final String LOGIN = "/api/session/login";
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String CONSENT = "/api/authorization/consent?state=";
    private static final String APPS = "/api/account/authorizations";
    private static final String CALLBACK = "http://localhost:8081/login/oauth2/code/jauth";
    private static final String WEB_CLIENT = "example-web";
    private static final String RESOURCE_CLIENT = "example-api";
    private static final String USERNAME = "redis-session-member";
    private static final String UNAVAILABLE_REDIS = "redis://127.0.0.1:1";

    @TempDir
    private Path directory;

    private final String password = UUID.randomUUID().toString();
    private final String webSecret = UUID.randomUUID().toString();
    private final String resourceSecret = UUID.randomUUID().toString();
    private final String verifier = UUID.randomUUID().toString() + UUID.randomUUID();

    @Test
    void remainsJdbcWithoutAnExplicitRedisSelection() throws Exception {
        try (var app = start(settings(), Map.of("JAUTH_REDIS_URL", UNAVAILABLE_REDIS));
                var browser = browser()) {
            assertThat(app.getBeansOfType(RedisConnectionFactory.class)).isEmpty();
            assertThat(app.getBeansOfType(RedisSessionRepository.class)).isEmpty();
            assertThat(app.getBeansOfType(JdbcIndexedSessionRepository.class)).hasSize(1);
            assertThat(get(app, browser, READINESS).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void redisOutageFailsReadinessWithoutFallingBackToJdbc() throws Exception {
        try (var app = start(settings(), redis(UNAVAILABLE_REDIS));
                var browser = browser()) {
            assertRedisOnly(app);
            var readiness = get(app, browser, READINESS);
            assertThat(readiness.statusCode()).isEqualTo(503);
            assertThat(readiness.body()).contains("\"status\":\"DOWN\"");
            assertThat(app.getBean(JdbcTemplate.class)
                            .queryForObject("select count(*) from spring_session", Integer.class))
                    .isZero();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = TEST_REDIS, matches = "rediss?://.+")
    void sharesAuthorizationJourneyAndEnforcesEpochAcrossInstances() throws Exception {
        var options = settings();
        boolean postgres = configurePostgres(options);
        var redis = redis(System.getenv(TEST_REDIS));
        try (var first = start(options, redis)) {
            try (var second = start(options, redis);
                    var browser = browser();
                    var other = browser()) {
                assertRedisOnly(first);
                assertRedisOnly(second);
                assertThat(get(first, browser, READINESS).statusCode()).isEqualTo(200);

                String authorizationCode = authorizeAcrossNodes(first, second, browser);
                assertThat(exchange(first, browser, authorizationCode).statusCode())
                        .isEqualTo(200);
                assertThat(get(second, browser, APPS).body()).contains(WEB_CLIENT);
                assertThat(location(login(first, other))).isEqualTo("/login?authenticated");
                assertThat(get(second, other, APPS).statusCode()).isEqualTo(200);
                var logout = post(first, other, "/api/account/sessions/revoke-all", "", true);
                assertThat(location(logout)).isEqualTo("/login?all-devices");
                assertThat(get(second, browser, APPS).statusCode()).isEqualTo(401);
                assertThat(first.getBean(JdbcTemplate.class)
                                .queryForObject("select count(*) from spring_session", Integer.class))
                        .isZero();
            } finally {
                if (postgres) {
                    first.getBean(Flyway.class).clean();
                }
            }
        }
    }

    private String authorizeAcrossNodes(
            ServletWebServerApplicationContext first, ServletWebServerApplicationContext second, HttpClient browser)
            throws Exception {
        var start = get(first, browser, authorizationRequest());
        assertThat(location(start)).contains("/login");
        var authenticated = login(second, browser);
        assertThat(location(authenticated)).contains(AUTHORIZE);
        URI resume = URI.create(location(authenticated));
        var consent = get(first, browser, resume.getRawPath() + "?" + resume.getRawQuery());
        assertThat(location(consent)).contains("/oauth/consent");
        String state = queryParameter(location(consent), "state");
        assertThat(get(second, browser, CONSENT + encode(state)).statusCode()).isEqualTo(200);
        String decision = form(Map.of("state", state, "client_id", WEB_CLIENT)) + "&scope=openid&scope=example.read";
        var granted = post(second, browser, AUTHORIZE, decision, true);
        String callback = location(granted);
        assertThat(callback).startsWith(CALLBACK);
        return queryParameter(callback, "code");
    }

    private HttpResponse<String> login(ServletWebServerApplicationContext app, HttpClient browser) throws Exception {
        return post(app, browser, LOGIN, form(Map.of("username", USERNAME, "password", password)), true);
    }

    private String authorizationRequest() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return AUTHORIZE + "?"
                + form(Map.of(
                        "response_type",
                        "code",
                        "client_id",
                        WEB_CLIENT,
                        "redirect_uri",
                        CALLBACK,
                        "scope",
                        "openid example.read",
                        "state",
                        UUID.randomUUID().toString(),
                        "code_challenge",
                        Base64.getUrlEncoder().withoutPadding().encodeToString(digest),
                        "code_challenge_method",
                        "S256"));
    }

    private HttpResponse<String> exchange(ServletWebServerApplicationContext app, HttpClient browser, String code)
            throws Exception {
        var credentials =
                Base64.getEncoder().encodeToString((WEB_CLIENT + ":" + webSecret).getBytes(StandardCharsets.US_ASCII));
        return send(
                browser,
                request(app, "/oauth2/token")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Authorization", "Basic " + credentials)
                        .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                                "grant_type",
                                "authorization_code",
                                "code",
                                code,
                                "code_verifier",
                                verifier,
                                "redirect_uri",
                                CALLBACK))))
                        .build());
    }

    private List<String> settings() throws Exception {
        var encoder = new BCryptPasswordEncoder();
        Path accounts = directory.resolve("account.properties");
        Files.writeString(accounts, "username=" + USERNAME + "\npasswordHash=" + encoder.encode(password) + "\n");
        return new ArrayList<>(List.of(
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--jauth.data-dir=" + directory.toString().replace('\\', '/'),
                "--JAUTH_LOCAL_ACCOUNT_FILE=" + accounts,
                "--JAUTH_WEB_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(webSecret),
                "--JAUTH_RESOURCE_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(resourceSecret),
                "--spring.data.redis.connect-timeout=500ms",
                "--spring.data.redis.timeout=1s"));
    }

    private static boolean configurePostgres(List<String> options) {
        String jdbc = System.getenv(TEST_POSTGRES);
        if (jdbc == null || !jdbc.startsWith(POSTGRES_URL_SCHEME)) {
            return false;
        }
        String schema = "session_redis_" + UUID.randomUUID().toString().replace("-", "");
        options.addAll(List.of(
                "--spring.datasource.url=" + jdbc + (jdbc.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                "--spring.datasource.username=" + System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                "--spring.datasource.password=" + System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"),
                "--spring.flyway.default-schema=" + schema,
                "--spring.flyway.clean-disabled=false"));
        return true;
    }

    private static Map<String, Object> redis(String url) {
        String certificate = System.getenv("JAUTH_TEST_REDIS_TLS_CERT");
        if (url.startsWith(REDISS_URL_PREFIX) && certificate != null) {
            return Map.of(
                    "JAUTH_SESSION_STORE",
                    "redis",
                    "JAUTH_REDIS_URL",
                    url,
                    "spring.data.redis.ssl.bundle",
                    "redis-fixture",
                    "spring.ssl.bundle.pem.redis-fixture.truststore.certificate",
                    Path.of(certificate).toUri().toString());
        }
        return Map.of("JAUTH_SESSION_STORE", "redis", "JAUTH_REDIS_URL", url);
    }

    private static ServletWebServerApplicationContext start(List<String> options, Map<String, Object> configuration) {
        var application = new SpringApplication(AuthServerApplication.class);
        application.setDefaultProperties(configuration);
        return (ServletWebServerApplicationContext) application.run(options.toArray(String[]::new));
    }

    private static void assertRedisOnly(ServletWebServerApplicationContext node) {
        assertThat(node.getBeansOfType(RedisConnectionFactory.class)).hasSize(1);
        assertThat(node.getBeansOfType(RedisSessionRepository.class)).hasSize(1);
        assertThat(node.getBeansOfType(JdbcIndexedSessionRepository.class)).isEmpty();
    }

    private static HttpResponse<String> get(ServletWebServerApplicationContext app, HttpClient client, String path)
            throws Exception {
        return send(client, request(app, path).GET().build());
    }

    private static HttpResponse<String> post(
            ServletWebServerApplicationContext app, HttpClient client, String path, String body, boolean csrf)
            throws Exception {
        var request = request(app, path).header("Content-Type", "application/x-www-form-urlencoded");
        if (csrf) {
            var token = JSONObjectUtils.parse(
                            get(app, client, "/api/session/csrf").body())
                    .get("token");
            request.header("X-CSRF-TOKEN", token.toString());
        }
        return send(
                client, request.POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private static HttpRequest.Builder request(ServletWebServerApplicationContext app, String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + app.getWebServer().getPort() + path))
                .timeout(Duration.ofSeconds(10));
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    private static String location(HttpResponse<String> result) {
        return result.headers().firstValue("Location").orElseThrow();
    }

    private static String queryParameter(String url, String parameter) {
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            String[] terms = pair.split("=", 2);
            if (parameter.equals(terms[0])) {
                return URLDecoder.decode(terms[1], StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Expected query parameter is missing");
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(field -> encode(field.getKey()) + "=" + encode(field.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
