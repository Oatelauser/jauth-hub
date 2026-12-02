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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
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
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;

class LocalWebAuthorizationTest {

    private static final String CALLBACK = "http://localhost:8081/login/oauth2/code/jauth";
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String ACCESS_SCOPE = "example.read";
    private static final String WEB_CLIENT = "example-web";
    private static final String RESOURCE_CLIENT = "example-api";
    private static final String USERNAME = "acceptance-user";
    private static final String APPS = "/api/account/authorizations";
    private static final String REFRESH_TOKEN = "refresh_token";
    private static final String ACCESS_TOKEN = "access_token";

    @TempDir
    private Path directory;

    private final String password = UUID.randomUUID().toString();
    private final String webSecret = UUID.randomUUID().toString();
    private final String apiSecret = UUID.randomUUID().toString();
    private final String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
    private ServletWebServerApplicationContext server;
    private HttpClient browser;
    private boolean postgres;

    @BeforeEach
    void startServer() throws Exception {
        var encoder = new BCryptPasswordEncoder();
        Path accounts = directory.resolve("account.properties");
        Files.writeString(accounts, "username=" + USERNAME + "\npasswordHash=" + encoder.encode(password) + "\n");
        var options = new ArrayList<>(List.of(
                "--server.port=0",
                "--jauth.data-dir=" + directory.toString().replace('\\', '/'),
                "--JAUTH_LOCAL_ACCOUNT_FILE=" + accounts,
                "--JAUTH_WEB_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(webSecret),
                "--JAUTH_RESOURCE_CLIENT_SECRET_HASH={bcrypt}" + encoder.encode(apiSecret),
                "--spring.main.banner-mode=off"));
        String jdbc = System.getenv("JAUTH_TEST_POSTGRES_URL");
        postgres = jdbc != null && jdbc.startsWith("jdbc:postgresql:");
        if (postgres) {
            configurePostgres(options, jdbc);
        }
        server = (ServletWebServerApplicationContext)
                SpringApplication.run(AuthServerApplication.class, options.toArray(String[]::new));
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
            try {
                if (postgres) {
                    server.getBean(Flyway.class).clean();
                }
            } finally {
                server.close();
            }
        }
    }

    private static void configurePostgres(List<String> options, String jdbc) {
        String schema = "rotation_" + UUID.randomUUID().toString().replace("-", "");
        String separator = jdbc.contains("?") ? "&" : "?";
        options.addAll(List.of(
                "--spring.datasource.url=" + jdbc + separator + "currentSchema=" + schema,
                "--spring.datasource.username=" + System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                "--spring.datasource.password=" + System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"),
                "--spring.flyway.default-schema=" + schema,
                "--spring.flyway.clean-disabled=false"));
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
        assertThat(tokens).containsKey(REFRESH_TOKEN);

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
                        "SELECT authorization_code_value, access_token_value, oidc_id_token_value, refresh_token_value "
                                + "FROM oauth2_authorization "
                                + "WHERE authorization_code_value = ?",
                        DigestAuthorizationServiceImpl.digest(code));
        assertThat(row.values())
                .containsExactlyInAnyOrder(
                        DigestAuthorizationServiceImpl.digest(code),
                        DigestAuthorizationServiceImpl.digest(accessToken),
                        DigestAuthorizationServiceImpl.digest((String) tokens.get("id_token")),
                        DigestAuthorizationServiceImpl.digest((String) tokens.get(REFRESH_TOKEN)));

        var replay = exchange(code, verifier, CALLBACK);
        assertThat(replay.statusCode()).isBetween(400, 499);
        assertThat(json(introspect(accessToken, RESOURCE_CLIENT, apiSecret))).containsEntry("active", false);
    }

    @Test
    void rotatesAndRevokesTheFamilyOnSpentTokenReplay() throws Exception {
        String code = approvedCode();
        var issued = json(exchange(code, verifier, CALLBACK));
        String oldAccess = (String) issued.get(ACCESS_TOKEN);
        String spent = (String) issued.get(REFRESH_TOKEN);
        var refreshed = json(refresh(spent));
        String newAccess = (String) refreshed.get(ACCESS_TOKEN);
        String newRefresh = (String) refreshed.get(REFRESH_TOKEN);
        assertThat(newRefresh).isNotEqualTo(spent);
        assertThat(newAccess).isNotEqualTo(oldAccess);
        assertThat(server.getBean(JdbcTemplate.class)
                        .queryForObject("select token_digest from jauth_spent_refresh", String.class))
                .isEqualTo(DigestAuthorizationServiceImpl.digest(spent));
        assertThat(server.getBean(JdbcTemplate.class)
                        .queryForList("select event_type from jauth_security_audit", String.class))
                .contains("app.authorized", "token.refreshed");

        assertActive(oldAccess, true);
        assertActive(newAccess, true);
        var history =
                server.getBean(OAuth2AuthorizationService.class).findByToken(oldAccess, OAuth2TokenType.ACCESS_TOKEN);
        assertThat(history.getToken(OidcIdToken.class).getToken().getSubject()).isEqualTo(history.getPrincipalName());
        var foreign =
                browser.send(refreshRequest(spent, RESOURCE_CLIENT, apiSecret), HttpResponse.BodyHandlers.ofString());
        assertInvalidGrant(foreign);
        assertActive(newAccess, true);
        assertInvalidGrant(refresh(spent));
        assertInvalidGrant(refresh(newRefresh));
        assertActive(oldAccess, false);
        assertActive(newAccess, false);
    }

    @Test
    void concurrentRefreshReplayRevokesEntireFamily() throws Exception {
        var issued = json(exchange(approvedCode(), verifier, CALLBACK));
        var request = refreshRequest((String) issued.get(REFRESH_TOKEN), WEB_CLIENT, webSecret);
        var first = browser.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = browser.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(first, second).join();
        var responses = java.util.List.of(first.join(), second.join());
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 400);
        var winner = json(responses.stream()
                .filter(response -> response.statusCode() == 200)
                .findFirst()
                .orElseThrow());
        assertActive((String) issued.get(ACCESS_TOKEN), false);
        assertActive((String) winner.get(ACCESS_TOKEN), false);
        assertInvalidGrant(refresh((String) winner.get(REFRESH_TOKEN)));
    }

    @Test
    void appliesIdleAndAbsoluteRefreshLimits() throws Exception {
        var issued = json(exchange(approvedCode(), verifier, CALLBACK));
        String refresh = (String) issued.get(REFRESH_TOKEN);
        var jdbc = server.getBean(JdbcTemplate.class);
        var digest = DigestAuthorizationServiceImpl.digest(refresh);
        var idle = jdbc.queryForObject(
                """
                select refresh_token_issued_at, refresh_token_expires_at, jauth_family_expires_at
                from oauth2_authorization
                where refresh_token_value = ?
                """,
                (row, index) -> List.of(
                        Duration.between(
                                row.getTimestamp(1).toInstant(),
                                row.getTimestamp(2).toInstant()),
                        Duration.between(
                                row.getTimestamp(1).toInstant(),
                                row.getTimestamp(3).toInstant())),
                digest);
        assertThat(idle).containsExactly(Duration.ofDays(7), Duration.ofDays(30));
        var expired = Instant.now().minusSeconds(1);
        jdbc.update(
                """
                update oauth2_authorization set refresh_token_issued_at = ?, refresh_token_expires_at = ?
                where refresh_token_value = ?
                """,
                expired.minus(Duration.ofDays(7)).atOffset(ZoneOffset.UTC),
                expired.atOffset(ZoneOffset.UTC),
                digest);
        assertInvalidGrant(refresh(refresh));
        var closeDeadline = Instant.now().plusSeconds(120).atOffset(ZoneOffset.UTC);
        jdbc.update("""
                update oauth2_authorization
                set refresh_token_expires_at = ?, jauth_family_expires_at = ? where refresh_token_value = ?
                """, Instant.now().plus(Duration.ofDays(7)).atOffset(ZoneOffset.UTC), closeDeadline, digest);
        var renewed = json(refresh(refresh));
        assertThat(((Number) renewed.get("expires_in")).longValue()).isBetween(0L, 120L);
        String newRefresh = (String) renewed.get(REFRESH_TOKEN);
        jdbc.update(
                "update oauth2_authorization set jauth_family_expires_at = ? where refresh_token_value = ?",
                Instant.now().minusSeconds(1).atOffset(ZoneOffset.UTC),
                DigestAuthorizationServiceImpl.digest(newRefresh));
        assertInvalidGrant(refresh(newRefresh));
        assertActive((String) renewed.get(ACCESS_TOKEN), false);
    }

    @Test
    void revokesHistoricalAccessOnCodeReuse() throws Exception {
        String code = approvedCode();
        var issued = json(exchange(code, verifier, CALLBACK));
        var renewed = json(refresh((String) issued.get(REFRESH_TOKEN)));
        assertInvalidGrant(exchange(code, verifier, CALLBACK));
        assertActive((String) issued.get(ACCESS_TOKEN), false);
        assertActive((String) renewed.get(ACCESS_TOKEN), false);
    }

    @Test
    void revokesEntireFamilyViaStandardEndpoint() throws Exception {
        var issued = json(exchange(approvedCode(), verifier, CALLBACK));
        String spent = (String) issued.get(REFRESH_TOKEN);
        var renewed = json(refresh(spent));
        var revocation = post("/oauth2/revoke", form(Map.of("token", spent)))
                .header("Authorization", basic(WEB_CLIENT, webSecret))
                .build();
        assertThat(browser.send(revocation, HttpResponse.BodyHandlers.ofString())
                        .statusCode())
                .isEqualTo(200);
        assertThat(browser.send(revocation, HttpResponse.BodyHandlers.ofString())
                        .statusCode())
                .isEqualTo(200);
        assertActive((String) issued.get(ACCESS_TOKEN), false);
        assertActive((String) renewed.get(ACCESS_TOKEN), false);
        assertInvalidGrant(refresh((String) renewed.get(REFRESH_TOKEN)));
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
    void revokingAnApplicationRemovesConsentTokensAndAnUnexchangedCode() throws Exception {
        assertThat(get(APPS).statusCode()).isEqualTo(401);
        String code = query(location(approve(reachConsent()))).get("code");
        var issued = json(exchange(code, verifier, CALLBACK));
        String token = (String) issued.get(ACCESS_TOKEN);
        var renewed = json(refresh((String) issued.get(REFRESH_TOKEN)));
        String successor = (String) renewed.get(ACCESS_TOKEN);
        assertActive(token, true);
        assertThat(get(APPS).body()).contains(WEB_CLIENT, ACCESS_SCOPE, "\"lastUsedAt\":\"");
        String pending = query(location(get(authorizationRequest(CALLBACK)))).get("code");
        assertThat(pending).isNotBlank();
        var id = Map.of("id", WEB_CLIENT);
        assertThat(submit(APPS + "/revoke", id).statusCode()).isEqualTo(403);
        assertThat(location(submit(APPS + "/revoke", csrfForm(id)))).isEqualTo("/account/apps?revoked");
        assertActive(token, false);
        assertActive(successor, false);
        assertInvalidGrant(refresh((String) renewed.get(REFRESH_TOKEN)));
        assertThat(exchange(pending, verifier, CALLBACK).statusCode()).isEqualTo(400);
        assertThat(get(APPS).body()).contains("\"applications\":[]");
        assertThat(location(get(authorizationRequest(CALLBACK)))).contains("/oauth/consent");
    }

    @Test
    void allDeviceLogoutRejectsOtherSessionsAndRetainsConsent() throws Exception {
        String code = query(location(approve(reachConsent()))).get("code");
        String token = (String) json(exchange(code, verifier, CALLBACK)).get("access_token");
        try (var other = HttpClient.newBuilder()
                .cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(3))
                .build()) {
            var login = Map.of("username", USERNAME, "password", password);
            assertThat(location(submit(other, "/api/session/login", csrfForm(other, login))))
                    .isEqualTo("/login?authenticated");
            assertThat(get(other, APPS).statusCode()).isEqualTo(200);
            var logout = submit("/api/account/sessions/revoke-all", csrfForm(Map.of()));
            assertThat(location(logout)).isEqualTo("/login?all-devices");
            assertThat(get(APPS).statusCode()).isEqualTo(401);
            assertThat(get(other, APPS).statusCode()).isEqualTo(401);
        }
        assertThat(json(introspect(token, RESOURCE_CLIENT, apiSecret))).containsEntry("active", false);
        assertThat(location(login(password))).isEqualTo("/login?authenticated");
        assertThat(get(APPS).body()).contains(WEB_CLIENT, ACCESS_SCOPE);
        assertThat(location(get(authorizationRequest(CALLBACK)))).startsWith(CALLBACK);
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

    private String approvedCode() throws Exception {
        return query(location(approve(reachConsent()))).get("code");
    }

    private HttpResponse<String> refresh(String value) throws Exception {
        return browser.send(refreshRequest(value, WEB_CLIENT, webSecret), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest refreshRequest(String token, String client, String secret) {
        return post("/oauth2/token", form(Map.of("grant_type", REFRESH_TOKEN, REFRESH_TOKEN, token)))
                .header("Authorization", basic(client, secret))
                .build();
    }

    private void assertActive(String token, boolean active) throws Exception {
        assertThat(json(introspect(token, RESOURCE_CLIENT, apiSecret))).containsEntry("active", active);
    }

    private static void assertInvalidGrant(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(JSONObjectUtils.parse(response.body())).containsEntry("error", "invalid_grant");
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
        return csrfForm(browser, fields);
    }

    private Map<String, String> csrfForm(HttpClient client, Map<String, String> fields) throws Exception {
        var csrf = json(get(client, "/api/session/csrf"));
        var result = new LinkedHashMap<>(fields);
        result.put((String) csrf.get("parameterName"), (String) csrf.get("token"));
        return result;
    }

    private HttpResponse<String> get(String path) throws Exception {
        return get(browser, path);
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> submit(String path, Map<String, String> fields) throws Exception {
        return submit(browser, path, fields);
    }

    private HttpResponse<String> submit(HttpClient client, String path, Map<String, String> fields) throws Exception {
        return client.send(post(path, form(fields)).build(), HttpResponse.BodyHandlers.ofString());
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
