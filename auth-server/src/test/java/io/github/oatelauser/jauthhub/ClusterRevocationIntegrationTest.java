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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@EnabledIfEnvironmentVariable(named = "JAUTH_TEST_POSTGRES_URL", matches = "jdbc:postgresql:.*")
class ClusterRevocationIntegrationTest {

    private static final String USERNAME = "cluster-user";
    private static final String WEB_CLIENT = "example-web";
    private static final String RESOURCE_CLIENT = "example-api";
    private static final String CALLBACK = "http://localhost:8081/login/oauth2/code/jauth";
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String APPS = "/api/account/authorizations";
    private static final String REFRESH_TOKEN = "refresh_token";
    private static final String ACCESS_TOKEN = "access_token";
    private static final int PARAMETER_PARTS = 2;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    @TempDir
    Path directory;

    private final String password = UUID.randomUUID().toString();
    private final String webSecret = UUID.randomUUID().toString();
    private final String apiSecret = UUID.randomUUID().toString();
    private final String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
    private ServletWebServerApplicationContext primary;
    private ServletWebServerApplicationContext replica;
    private HttpClient browser;
    private HttpClient machine;

    @BeforeEach
    void start() throws Exception {
        var encoder = new BCryptPasswordEncoder();
        Path account = directory.resolve("account.properties");
        Files.writeString(account, "username=" + USERNAME + "\npasswordHash=" + encoder.encode(password) + "\n");

        String postgres = System.getenv("JAUTH_TEST_POSTGRES_URL");
        String schema = "cluster_revocation_" + UUID.randomUUID().toString().replace("-", "");
        String separator = postgres.contains("?") ? "&" : "?";
        String[] options = {
            "--server.port=0",
            "--jauth.data-dir=" + directory.toString().replace('\\', '/'),
            "--JAUTH_LOCAL_ACCOUNT_FILE=" + account,
            "--JAUTH_WEB_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(webSecret),
            "--JAUTH_RESOURCE_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(apiSecret),
            "--spring.datasource.url=" + postgres + separator + "currentSchema=" + schema,
            "--spring.datasource.username=" + System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
            "--spring.datasource.password=" + System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"),
            "--spring.flyway.default-schema=" + schema,
            "--spring.flyway.clean-disabled=false",
            "--spring.main.banner-mode=off"
        };
        primary = startNode(options);
        replica = startNode(options);
        assertThat(primary.getWebServer().getPort())
                .isNotEqualTo(replica.getWebServer().getPort());
        browser = HttpClient.newBuilder()
                .cookieHandler(new CookieManager())
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
        machine = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
    }

    @AfterEach
    void stop() {
        try {
            if (browser != null) {
                browser.close();
            }
            if (machine != null) {
                machine.close();
            }
            if (replica != null) {
                replica.close();
            }
        } finally {
            if (primary != null) {
                try {
                    primary.getBean(Flyway.class).clean();
                } finally {
                    primary.close();
                }
            }
        }
    }

    @Test
    void racingRefreshesAcrossNodesInvalidateTheFamilyEverywhere() throws Exception {
        var initial = acceptFirstGrant();
        assertActiveOnBoth(initial.access(), true);

        var first = machine.sendAsync(refresh(primary, initial.refresh()), HttpResponse.BodyHandlers.ofString());
        var second = machine.sendAsync(refresh(replica, initial.refresh()), HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(first, second).join();
        var results = List.of(first.join(), second.join());
        assertThat(results).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 400);
        var successor = readTokens(results.stream()
                .filter(result -> result.statusCode() == 200)
                .findFirst()
                .orElseThrow());
        assertInvalidGrant(results.stream()
                .filter(result -> result.statusCode() == 400)
                .findFirst()
                .orElseThrow());

        assertActiveOnBoth(initial.access(), false);
        assertActiveOnBoth(successor.access(), false);
        assertInvalidGrant(send(machine, refresh(primary, successor.refresh())));
        assertInvalidGrant(send(machine, refresh(replica, successor.refresh())));
    }

    @Test
    void revokingApplicationWhileReplicaRefreshesCannotRestoreGrant() throws Exception {
        var initial = acceptFirstGrant();
        var current = readTokens(send(machine, refresh(replica, initial.refresh())));
        assertActiveOnBoth(initial.access(), true);
        assertActiveOnBoth(current.access(), true);
        String siblingCode = parameter(location(send(browser, authorizationRequest(primary))), "code");
        assertThat(siblingCode).isNotBlank();

        var revokeForm = csrfForm(primary, Map.of("id", WEB_CLIENT));
        var revoke = browser.sendAsync(
                post(primary, APPS + "/revoke", form(revokeForm)).build(), HttpResponse.BodyHandlers.ofString());
        var rotation = machine.sendAsync(refresh(replica, current.refresh()), HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(revoke, rotation).join();
        assertThat(location(revoke.join())).isEqualTo("/account/apps?revoked");
        assertRaceOutcome(rotation.join());

        assertActiveOnBoth(initial.access(), false);
        assertActiveOnBoth(current.access(), false);
        assertInvalidGrant(send(machine, refresh(primary, current.refresh())));
        assertInvalidGrant(send(machine, refresh(replica, current.refresh())));
        assertInvalidGrant(send(machine, exchange(primary, siblingCode)));
        assertInvalidGrant(send(machine, exchange(replica, siblingCode)));
        assertThat(json(send(browser, request(replica, APPS).GET().build()))).containsEntry("applications", List.of());
        assertThat(location(send(browser, authorizationRequest(replica)))).contains("/oauth/consent");
    }

    private void assertRaceOutcome(HttpResponse<String> outcome) throws Exception {
        if (outcome.statusCode() == HttpStatus.OK.value()) {
            var issued = readTokens(outcome);
            assertActiveOnBoth(issued.access(), false);
            assertInvalidGrant(send(machine, refresh(primary, issued.refresh())));
            assertInvalidGrant(send(machine, refresh(replica, issued.refresh())));
        } else {
            assertInvalidGrant(outcome);
        }
    }

    private Credentials acceptFirstGrant() throws Exception {
        assertThat(location(send(browser, authorizationRequest(primary)))).contains("/login");
        var loginFields = csrfForm(primary, Map.of("username", USERNAME, "password", password));
        String resume = location(send(
                browser, post(primary, "/api/session/login", form(loginFields)).build()));
        URI resumed = URI.create(resume);
        var consent = send(
                browser,
                request(primary, resumed.getRawPath() + "?" + resumed.getRawQuery())
                        .GET()
                        .build());
        String state = parameter(location(consent), "state");
        String fields = form(csrfForm(primary, Map.of("state", state, "client_id", WEB_CLIENT)))
                + "&scope=openid&scope=example.read";
        String code = parameter(
                location(send(browser, post(primary, AUTHORIZE, fields).build())), "code");
        assertThat(code).isNotBlank();
        return readTokens(send(machine, exchange(primary, code)));
    }

    private HttpRequest authorizationRequest(ServletWebServerApplicationContext node) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8));
        return request(
                        node,
                        AUTHORIZE + "?"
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
                                        "S256")))
                .GET()
                .build();
    }

    private Map<String, String> csrfForm(ServletWebServerApplicationContext node, Map<String, String> fields)
            throws Exception {
        var csrf = json(send(browser, request(node, "/api/session/csrf").GET().build()));
        var result = new LinkedHashMap<>(fields);
        result.put((String) csrf.get("parameterName"), (String) csrf.get("token"));
        return result;
    }

    private HttpRequest refresh(ServletWebServerApplicationContext node, String value) {
        return tokenRequest(node, Map.of("grant_type", REFRESH_TOKEN, REFRESH_TOKEN, value));
    }

    private HttpRequest exchange(ServletWebServerApplicationContext node, String code) {
        return tokenRequest(
                node,
                Map.of(
                        "grant_type",
                        "authorization_code",
                        "code",
                        code,
                        "code_verifier",
                        verifier,
                        "redirect_uri",
                        CALLBACK));
    }

    private HttpRequest tokenRequest(ServletWebServerApplicationContext node, Map<String, String> values) {
        return post(node, "/oauth2/token", form(values))
                .header("Authorization", basic(WEB_CLIENT, webSecret))
                .build();
    }

    private void assertActiveOnBoth(String token, boolean active) throws Exception {
        for (var node : List.of(primary, replica)) {
            var introspection = post(node, "/oauth2/introspect", form(Map.of("token", token)))
                    .header("Authorization", basic(RESOURCE_CLIENT, apiSecret))
                    .build();
            assertThat(json(send(machine, introspection))).containsEntry("active", active);
        }
    }

    private static void assertInvalidGrant(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(JSONObjectUtils.parse(response.body())).containsEntry("error", "invalid_grant");
    }

    private static Credentials readTokens(HttpResponse<String> response) throws Exception {
        var parsed = json(response);
        var credentials = new Credentials((String) parsed.get(ACCESS_TOKEN), (String) parsed.get(REFRESH_TOKEN));
        assertThat(credentials.access()).isNotBlank();
        assertThat(credentials.refresh()).isNotBlank();
        return credentials;
    }

    private static ServletWebServerApplicationContext startNode(String... options) {
        return (ServletWebServerApplicationContext) SpringApplication.run(AuthServerApplication.class, options);
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder post(ServletWebServerApplicationContext node, String path, String body) {
        return request(node, path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private static HttpRequest.Builder request(ServletWebServerApplicationContext node, String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + node.getWebServer().getPort() + path))
                .timeout(REQUEST_TIMEOUT);
    }

    private static Map<String, Object> json(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        return JSONObjectUtils.parse(response.body());
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElseThrow();
    }

    private static String parameter(String uri, String name) {
        String query = URI.create(uri).getRawQuery();
        if (query == null) {
            throw new IllegalStateException("Response did not contain protocol parameters");
        }
        for (String entry : query.split("&")) {
            String[] pair = entry.split("=", PARAMETER_PARTS);
            if (pair.length == PARAMETER_PARTS && name.equals(pair[0])) {
                return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Response omitted the expected protocol parameter");
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String basic(String client, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((client + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private record Credentials(String access, String refresh) {}
}
