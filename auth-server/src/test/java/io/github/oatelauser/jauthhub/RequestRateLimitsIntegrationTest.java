package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletResponse;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import tools.jackson.databind.json.JsonMapper;

class RequestRateLimitsIntegrationTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-02T10:30:10Z"), ZoneOffset.UTC);
    private static final String POSTGRES = "JAUTH_TEST_POSTGRES_URL";
    private static final String LIMIT = "X-RateLimit-Limit";
    private static final String REMAINING = "X-RateLimit-Remaining";
    private static final String RESET = "X-RateLimit-Reset";
    private static final String EXTERNAL_SIGNUP = "/api/session/external-signup";
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final int BCRYPT_COST = 10;
    private static final int TOTAL_TRIES = 6;
    private static final int SHARED_LIMIT = 2;
    private static final int PARALLEL_WINDOWS = 12;
    private static final int EXPIRED_BUCKETS = 5000;

    @TempDir
    Path scratch;

    private final String webCredential = UUID.randomUUID().toString();
    private final String resourceCredential = UUID.randomUUID().toString();

    @Test
    void limitsNativeFormsAndAuthenticatedClientsWithoutCouplingEndpoints() throws Exception {
        try (var app = start();
                var browser = HttpClient.newBuilder()
                        .cookieHandler(new CookieManager())
                        .build()) {
            String origin = "http://127.0.0.1:" + app.getWebServer().getPort();
            assertBrowserThrottling(browser, origin);
            assertProtocolQuotas(browser, origin);
        }
    }

    @Test
    void h2WindowIsSharedAcrossIndependentStoresAndThenExpires() throws Exception {
        var source =
                new DriverManagerDataSource("jdbc:h2:mem:quota-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        migrate(source, "h2");
        assertSharedWindows(new JdbcTemplate(source));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES, matches = "jdbc:postgresql:.*")
    void postgresWindowsRemainBoundedWhenBothNodesAdmitRequests() throws Exception {
        String url = System.getenv(POSTGRES);
        String username = System.getenv("JAUTH_TEST_POSTGRES_USERNAME");
        String password = System.getenv("JAUTH_TEST_POSTGRES_PASSWORD");
        String schema = "jauth_rate_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        // The identifier is generated locally and contains only lowercase letters, digits, and underscores.
        admin.execute("create schema " + schema);
        try {
            String separator = url.contains("?") ? "&" : "?";
            var source = new DriverManagerDataSource(url + separator + "currentSchema=" + schema, username, password);
            migrate(source, "postgresql");
            assertSharedWindows(new JdbcTemplate(source));
        } finally {
            admin.execute("drop schema " + schema + " cascade");
        }
    }

    private void assertBrowserThrottling(HttpClient browser, String origin) throws Exception {
        var csrf =
                browser.send(request(origin, "/api/session/csrf").GET().build(), HttpResponse.BodyHandlers.ofString());
        var form = JsonMapper.builder().build().readTree(csrf.body());
        String field = form.get("parameterName").asString();
        String token = form.get("token").asString();
        String csrfPair = encode(field) + "=" + encode(token);
        String login = "username=unknown-user&password=wrong&" + csrfPair;
        assertThat(post(browser, origin, "/api/session/login", login, null, false)
                        .statusCode())
                .isEqualTo(303);
        var limited = post(browser, origin, "/api/session/login", login, null, false);
        assertQuota(limited);
        assertThat(limited.body()).contains("rate_limited");
        var navigation = post(browser, origin, "/api/session/login", login, null, true);
        assertThat(navigation.statusCode()).isEqualTo(HttpServletResponse.SC_SEE_OTHER);
        assertThat(navigation.headers().firstValue("Location")).contains("/login?rate_limited");

        String verify = "/api/session/mfa/verify";
        String challenge = "interactionId=missing&code=unused&method=recovery&" + csrfPair;
        assertThat(post(browser, origin, verify, challenge, null, true).statusCode())
                .isEqualTo(HttpServletResponse.SC_SEE_OTHER);
        var limitedChallenge = post(browser, origin, verify, challenge, null, true);
        assertThat(limitedChallenge.statusCode()).isEqualTo(HttpServletResponse.SC_SEE_OTHER);
        assertThat(limitedChallenge.headers().firstValue("Location"))
                .contains("/auth/mfa?error=rate_limited&method=recovery");
        assertThat(limitedChallenge.headers().firstValue("Retry-After")).contains("50");

        String signup = "confirmationId=missing&username=unavailable&" + csrfPair;
        assertThat(post(browser, origin, EXTERNAL_SIGNUP, signup, null, true)
                        .headers()
                        .firstValue("Location"))
                .contains("/register/external?error=expired");
        assertQuota(post(browser, origin, EXTERNAL_SIGNUP + "/verify", signup + "&token=unused", null, false));
        var limitedResend = post(browser, origin, EXTERNAL_SIGNUP + "/resend", signup, null, true);
        assertThat(limitedResend.statusCode()).isEqualTo(HttpServletResponse.SC_SEE_OTHER);
        assertThat(limitedResend.headers().firstValue("Location")).contains("/register/external?error=rate_limited");
    }

    private void assertProtocolQuotas(HttpClient browser, String origin) throws Exception {
        String client = basic(WebClientConfiguration.WEB_CLIENT, webCredential);
        String resource = basic(WebClientConfiguration.RESOURCE, resourceCredential);
        String refresh = "grant_type=refresh_token&refresh_token=missing";
        var wrongClient = post(
                browser, origin, "/oauth2/token", refresh, basic(WebClientConfiguration.WEB_CLIENT, "wrong"), false);
        assertThat(wrongClient.statusCode()).isEqualTo(401);
        var first = post(browser, origin, "/oauth2/token", refresh, client, false);
        assertThat(first.statusCode()).isEqualTo(400);
        assertThat(first.body()).contains("invalid_grant");
        assertQuotaHeaders(first);
        var limited = post(browser, origin, "/oauth2/token", refresh, client, false);
        assertQuota(limited);
        assertThat(limited.body()).contains("temporarily_unavailable");
        assertThat(post(browser, origin, "/oauth2/introspect", "token=missing", resource, false)
                        .body())
                .contains("\"active\":false");
        assertQuota(post(browser, origin, "/oauth2/introspect", "token=missing", resource, false));
        assertThat(post(browser, origin, "/oauth2/revoke", "token=missing", client, false)
                        .statusCode())
                .isEqualTo(200);
        assertQuota(post(browser, origin, "/oauth2/revoke", "token=missing", client, false));
    }

    private static void assertQuota(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertQuotaHeaders(response);
        assertThat(response.headers().firstValue("Retry-After")).contains("50");
    }

    private static void assertQuotaHeaders(HttpResponse<String> response) {
        assertThat(response.headers().firstValue(LIMIT)).contains("1");
        assertThat(response.headers().firstValue(REMAINING)).contains("0");
        assertThat(response.headers().firstValue(RESET))
                .contains(Long.toString(FIXED.instant().getEpochSecond() + 50));
    }

    private static void assertSharedWindows(JdbcTemplate jdbc) throws Exception {
        var first = new RequestRateLimits(jdbc, FIXED);
        var second = new RequestRateLimits(jdbc, FIXED);
        List<CompletableFuture<Boolean>> checks = new ArrayList<>(TOTAL_TRIES);
        for (int attempt = 0; attempt < TOTAL_TRIES; attempt++) {
            RequestRateLimits node = attempt % 2 == 0 ? first : second;
            checks.add(CompletableFuture.supplyAsync(
                    () -> node.take("shared", SHARED_LIMIT).accepted()));
        }
        long authorized = 0;
        for (var check : checks) {
            if (Boolean.TRUE.equals(check.get(HTTP_TIMEOUT.toSeconds(), TimeUnit.SECONDS))) {
                authorized++;
            }
        }
        assertThat(authorized).isEqualTo(SHARED_LIMIT);
        assertRacingWindowCreation(first, second);
        addExpiredBuckets(jdbc);
        Clock later = Clock.offset(FIXED, Duration.ofMinutes(5));
        var next = new RequestRateLimits(jdbc, later);
        assertThat(next.take("shared", SHARED_LIMIT).remaining()).isEqualTo(1);
        next.cleanup();
        assertThat(jdbc.queryForObject("select count(*) from jauth_rate_window", Integer.class))
                .isEqualTo(1);
    }

    private static void assertRacingWindowCreation(RequestRateLimits first, RequestRateLimits second) throws Exception {
        for (int index = 0; index < PARALLEL_WINDOWS; index++) {
            String bucket = "fresh-" + index;
            var firstCheck = CompletableFuture.supplyAsync(
                    () -> first.take(bucket, SHARED_LIMIT).accepted());
            var secondCheck = CompletableFuture.supplyAsync(
                    () -> second.take(bucket, SHARED_LIMIT).accepted());
            assertThat(firstCheck.get(HTTP_TIMEOUT.toSeconds(), TimeUnit.SECONDS))
                    .isTrue();
            assertThat(secondCheck.get(HTTP_TIMEOUT.toSeconds(), TimeUnit.SECONDS))
                    .isTrue();
        }
    }

    private static void addExpiredBuckets(JdbcTemplate jdbc) {
        long expiredWindow =
                FIXED.instant().getEpochSecond() / Duration.ofMinutes(1).toSeconds();
        jdbc.batchUpdate(
                "insert into jauth_rate_window (bucket_digest, window_number, request_count) values (?, ?, 1)",
                IntStream.range(0, EXPIRED_BUCKETS)
                        .mapToObj(bucket -> new Object[] {"expired-" + bucket, expiredWindow})
                        .toList());
    }

    private ServletWebServerApplicationContext start() {
        var passwords = new BCryptPasswordEncoder(BCRYPT_COST);
        return (ServletWebServerApplicationContext) SpringApplication.run(
                new Class<?>[] {AuthServerApplication.class, FixedQuota.class}, new String[] {
                    "--server.port=0",
                    "--jauth.data-dir=" + scratch.toAbsolutePath().toString().replace('\\', '/'),
                    "--JAUTH_WEB_CLIENT_SECRET_HASH={bcrypt}" + passwords.encode(webCredential),
                    "--JAUTH_RESOURCE_CLIENT_SECRET_HASH={bcrypt}" + passwords.encode(resourceCredential),
                    "--jauth.rate-limit.login-account-peer=1",
                    "--jauth.rate-limit.account-recovery-peer=1",
                    "--jauth.rate-limit.second-factor-peer=1",
                    "--jauth.rate-limit.token-client=1",
                    "--jauth.rate-limit.introspection-client=1",
                    "--jauth.rate-limit.revocation-client=1",
                    "--spring.main.banner-mode=off"
                });
    }

    private static void migrate(DriverManagerDataSource dataSource, String vendor) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:jauth/db/migration/" + vendor)
                .load()
                .migrate();
    }

    private static HttpResponse<String> post(
            HttpClient browser, String origin, String path, String body, String basic, boolean navigate)
            throws Exception {
        var request = request(origin, path).header("Content-Type", "application/x-www-form-urlencoded");
        if (basic != null) {
            request.header("Authorization", basic);
        }
        if (navigate) {
            request.header("Sec-Fetch-Mode", "navigate");
        }
        return browser.send(
                request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder request(String origin, String path) {
        return HttpRequest.newBuilder(URI.create(origin + path)).timeout(HTTP_TIMEOUT);
    }

    private static String basic(String id, String credential) {
        return "Basic " + Base64.getEncoder().encodeToString((id + ":" + credential).getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedQuota {
        @Bean
        @Primary
        RequestRateLimits fixedRateLimits(JdbcTemplate jdbc) {
            return new RequestRateLimits(jdbc, FIXED);
        }
    }
}
