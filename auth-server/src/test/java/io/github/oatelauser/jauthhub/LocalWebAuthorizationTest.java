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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;

class LocalWebAuthorizationTest {

    private static final String CALLBACK = "http://localhost:8081/login/oauth2/code/jauth";
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String ACCESS_SCOPE = "example.read";
    private static final String WEB_CLIENT = "example-web";
    private static final String RESOURCE_CLIENT = "example-api";
    private static final String USERNAME = "acceptance-user";

    @TempDir
    private Path directory;

    private final String password = UUID.randomUUID().toString();
    private final String webSecret = UUID.randomUUID().toString();
    private final String apiSecret = UUID.randomUUID().toString();
    private final String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
    private ServletWebServerApplicationContext server;
    private HttpClient browser;

    @BeforeEach
    void startServer() throws Exception {
        var encoder = new BCryptPasswordEncoder();
        Path accounts = directory.resolve("account.properties");
        Files.writeString(accounts, "username=" + USERNAME + "\npasswordHash=" + encoder.encode(password) + "\n");
        server = (ServletWebServerApplicationContext) SpringApplication.run(
                AuthServerApplication.class,
                "--server.port=0",
                "--jauth.data-dir=" + directory.toString().replace('\\', '/'),
                "--JAUTH_LOCAL_ACCOUNT_FILE=" + accounts,
                "--JAUTH_WEB_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(webSecret),
                "--JAUTH_RESOURCE_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(apiSecret),
                "--spring.main.banner-mode=off");
        browser = HttpClient.newBuilder()
                .cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    @AfterEach
    void stopServer() {
        if (browser != null) {
            browser.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @Test
    void authenticatesAndIssuesAnAudienceRestrictedOpaqueToken() throws Exception {
        String state = reachConsent();
        var consent = json(get("/api/authorization/consent?state=" + encode(state)));
        assertThat(consent).containsEntry("clientId", WEB_CLIENT);
        var approval = approve(state);
        assertThat(approval.statusCode()).isBetween(300, 399);
        assertThat(location(approval)).startsWith(CALLBACK);
        String code = query(location(approval)).get("code");
        assertThat(code).isNotBlank();

        var wrongVerifier = exchange(code, verifier + "wrong", CALLBACK);
        assertThat(wrongVerifier.statusCode()).isBetween(400, 499);
        var wrongRedirect = exchange(code, verifier, CALLBACK + "-other");
        assertThat(wrongRedirect.statusCode()).isBetween(400, 499);

        var tokens = json(exchange(code, verifier, CALLBACK));
        var accessToken = (String) tokens.get("access_token");
        assertThat(accessToken).isNotBlank().doesNotContain(".");
        var jwt = server.getBean(JwtDecoder.class).decode((String) tokens.get("id_token"));
        assertThat(jwt.getAudience()).containsExactly(WEB_CLIENT);
        assertThat(jwt.getSubject()).isNotEqualTo(USERNAME);
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
        Number authTime = jwt.getClaim("auth_time");
        assertThat(authTime.longValue()).isLessThanOrEqualTo(jwt.getIssuedAt().getEpochSecond());
        assertThat(tokens).doesNotContainKey("refresh_token");

        assertThat(json(introspect(accessToken, RESOURCE_CLIENT, apiSecret)))
                .containsEntry("active", true)
                .containsEntry("aud", java.util.List.of(RESOURCE_CLIENT))
                .containsEntry("sub", jwt.getSubject());
        assertThat(introspect(accessToken, WEB_CLIENT, webSecret).statusCode()).isBetween(400, 499);
        assertThat(json(introspect(code, RESOURCE_CLIENT, apiSecret))).containsEntry("active", false);
        assertThat(json(introspect(DigestAuthorizationServiceImpl.digest(accessToken), RESOURCE_CLIENT, apiSecret)))
                .containsEntry("active", false);

        Map<String, Object> row = server.getBean(JdbcTemplate.class)
                .queryForMap(
                        "SELECT authorization_code_value, access_token_value, oidc_id_token_value FROM oauth2_authorization "
                                + "WHERE authorization_code_value = ?",
                        DigestAuthorizationServiceImpl.digest(code));
        assertThat(row.values())
                .containsExactlyInAnyOrder(
                        DigestAuthorizationServiceImpl.digest(code),
                        DigestAuthorizationServiceImpl.digest(accessToken),
                        DigestAuthorizationServiceImpl.digest((String) tokens.get("id_token")));

        var replay = exchange(code, verifier, CALLBACK);
        assertThat(replay.statusCode()).isBetween(400, 499);
        assertThat(json(introspect(accessToken, RESOURCE_CLIENT, apiSecret))).containsEntry("active", false);
    }

    @Test
    void deniesAuthorizationAndRejectsConsentWithoutCsrfOrSession() throws Exception {
        String state = reachConsent();
        var withoutCsrf = submit(AUTHORIZE, Map.of("client_id", WEB_CLIENT, "state", state, "scope", ACCESS_SCOPE));
        assertThat(withoutCsrf.statusCode()).isEqualTo(403);
        try (HttpClient unauthenticated = HttpClient.newHttpClient()) {
            var response = unauthenticated.send(
                    request("/api/authorization/consent?state=" + encode(state))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isBetween(400, 499);
        }
        var denial = submit(AUTHORIZE, csrfForm(Map.of("client_id", WEB_CLIENT, "state", state)));
        assertThat(location(denial)).startsWith(CALLBACK);
        assertThat(query(location(denial)))
                .containsEntry("error", "access_denied")
                .doesNotContainKey("code");
        assertThat(get("/api/authorization/consent?state=" + encode(state)).statusCode())
                .isBetween(400, 499);
    }

    @Test
    void onlyOneConcurrentExchangeSucceeds() throws Exception {
        var approval = approve(reachConsent());
        String code = query(location(approval)).get("code");
        HttpRequest request = exchangeRequest(code, verifier, CALLBACK);
        var responseA = browser.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var responseB = browser.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(responseA, responseB).join();
        assertThat(java.util.List.of(
                        responseA.join().statusCode(), responseB.join().statusCode()))
                .containsExactlyInAnyOrder(200, 400);
    }

    @Test
    void expiresConsentWithTheSessionAndNeverRedirectsToUnregisteredCallbacks() throws Exception {
        var wrongCallback = get(authorizationRequest(CALLBACK + "-unregistered"));
        assertThat(wrongCallback.statusCode()).isBetween(400, 499);
        assertThat(wrongCallback.headers().firstValue("Location")).isEmpty();

        String state = reachConsent();
        server.getBean(JdbcTemplate.class).update("UPDATE spring_session SET last_access_time = 0, expiry_time = 0");
        var expired = get("/api/authorization/consent?state=" + encode(state));
        assertThat(expired.statusCode()).isBetween(400, 499);
    }

    private String reachConsent() throws Exception {
        var first = get(authorizationRequest(CALLBACK));
        assertThat(location(first)).contains("/login");
        var missingCsrf = submit("/api/session/login", Map.of("username", USERNAME, "password", password));
        assertThat(missingCsrf.statusCode()).isEqualTo(403);
        var wrong = login(password + "-wrong");
        assertThat(location(wrong)).contains("/login?error");
        var success = login(password);
        assertThat(location(success)).contains(AUTHORIZE);
        var consent = get(relative(location(success)));
        assertThat(location(consent)).contains("/oauth/consent");
        return query(location(consent)).get("state");
    }

    private HttpResponse<String> login(String credential) throws Exception {
        return submit("/api/session/login", csrfForm(Map.of("username", USERNAME, "password", credential)));
    }

    private HttpResponse<String> approve(String state) throws Exception {
        String form =
                form(csrfForm(Map.of("state", state, "client_id", WEB_CLIENT))) + "&scope=openid&scope=" + ACCESS_SCOPE;
        return browser.send(post(AUTHORIZE, form).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String authorizationRequest(String redirect) throws Exception {
        String challenge = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8)));
        return AUTHORIZE + "?"
                + form(Map.of(
                        "response_type",
                        "code",
                        "client_id",
                        WEB_CLIENT,
                        "redirect_uri",
                        redirect,
                        "scope",
                        "openid " + ACCESS_SCOPE,
                        "state",
                        UUID.randomUUID().toString(),
                        "code_challenge",
                        challenge,
                        "code_challenge_method",
                        "S256"));
    }

    private HttpResponse<String> exchange(String code, String proof, String callback) throws Exception {
        return browser.send(exchangeRequest(code, proof, callback), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest exchangeRequest(String code, String proof, String callback) {
        return post(
                        "/oauth2/token",
                        form(Map.of(
                                "grant_type",
                                "authorization_code",
                                "code",
                                code,
                                "code_verifier",
                                proof,
                                "redirect_uri",
                                callback)))
                .header("Authorization", basic(WEB_CLIENT, webSecret))
                .build();
    }

    private HttpResponse<String> introspect(String token, String client, String secret) throws Exception {
        return browser.send(
                post("/oauth2/introspect", form(Map.of("token", token)))
                        .header("Authorization", basic(client, secret))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, String> csrfForm(Map<String, String> fields) throws Exception {
        var csrf = json(get("/api/session/csrf"));
        var result = new LinkedHashMap<>(fields);
        result.put((String) csrf.get("parameterName"), (String) csrf.get("token"));
        return result;
    }

    private HttpResponse<String> get(String path) throws Exception {
        return browser.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> submit(String path, Map<String, String> fields) throws Exception {
        return browser.send(post(path, form(fields)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder post(String path, String body) {
        return request(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + server.getWebServer().getPort() + path))
                .timeout(Duration.ofSeconds(12));
    }

    private static Map<String, Object> json(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        return JSONObjectUtils.parse(response.body());
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElseThrow();
    }

    private static String relative(String url) {
        URI uri = URI.create(url);
        return uri.getRawQuery() == null ? uri.getRawPath() : uri.getRawPath() + "?" + uri.getRawQuery();
    }

    private static Map<String, String> query(String url) {
        var result = new LinkedHashMap<String, String>();
        String query = URI.create(url).getRawQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                String[] parts = pair.split("=", 2);
                result.put(
                        URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(parts.length == 2 ? parts[1] : "", StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static String form(Map<String, String> values) {
        return values.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String basic(String client, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((client + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }
}
