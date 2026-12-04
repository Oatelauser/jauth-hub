package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import java.text.ParseException;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class ManagedClientProtocolIntegrationTest {

    private static final String APPS = "/api/developer/apps";
    private static final String AUTHORIZED_APPS = "/api/account/authorizations";
    private static final String USER = "registered-developer";
    private static final String EMAIL = "developer@example.test";
    private static final String CALLBACK = "http://localhost:39167/callback";
    private static final String PUBLIC_ORIGIN = "http://localhost:39167";
    private static final String INFO = "userinfo";
    private static final String OPENID = "openid";
    private static final String PROFILE_SCOPE = "profile";
    private static final String EMAIL_SCOPE = "email";
    private static final String ACCESS = "access_token";
    private static final String REFRESH = "refresh_token";
    private static final String ID_TOKEN = "id_token";
    private static final String NOTES = "notes-api";
    private static final String READ_NOTES = "read:notes";

    @TempDir
    Path scratch;

    private final String password = UUID.randomUUID().toString();
    private final String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
    private ServletWebServerApplicationContext app;
    private HttpClient browser;
    private String administrator;

    @BeforeEach
    void start() throws Exception {
        var fixture = scratch.resolve("account.properties");
        Files.writeString(
                fixture, "username=" + USER + "\npasswordHash=" + new BCryptPasswordEncoder().encode(password) + "\n");
        app = (ServletWebServerApplicationContext) SpringApplication.run(
                AuthServerApplication.class,
                "--server.port=0",
                "--jauth.data-dir=" + scratch.toAbsolutePath().toString().replace('\\', '/'),
                "--JAUTH_LOCAL_ACCOUNT_FILE=" + fixture,
                "--JAUTH_ACCOUNT_MAIL_POLICY=no-mail",
                "--jauth.developer.open-management=true",
                "--spring.main.banner-mode=off");
        var jdbc = app.getBean(JdbcTemplate.class);
        jdbc.update("update jauth_local_account set verified_email = ? where username = ?", EMAIL, USER);
        administrator = UUID.randomUUID().toString();
        jdbc.update(
                "insert into jauth_local_account (id, username, enabled, is_admin) values (?, ?, true, true)",
                administrator,
                "catalog-administrator");
        browser = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        assertThat(send(formRequest("/api/session/login", Map.of("username", USER, "password", password))
                                .header("X-CSRF-TOKEN", csrf())
                                .build())
                        .statusCode())
                .isEqualTo(303);
    }

    @AfterEach
    void stop() {
        if (browser != null) {
            browser.close();
        }
        if (app != null) {
            app.close();
        }
    }

    @Test
    void publicClientRequiresExactRedirectAndPkceAndGetsScopedUserInfo() throws Exception {
        var scopes = List.of(OPENID, PROFILE_SCOPE, EMAIL_SCOPE);
        var creation = create("public", INFO, scopes);
        var client = application(creation);
        assertThat(creation.get("clientSecret")).isNull();
        String clientId = (String) client.get("clientId");
        var browserPreflight = preflight(PUBLIC_ORIGIN);
        assertThat(browserPreflight.headers().firstValue("Access-Control-Allow-Origin"))
                .hasValue(PUBLIC_ORIGIN);
        assertThat(browserPreflight.headers().firstValue("Access-Control-Allow-Credentials"))
                .isEmpty();
        assertThat(preflight("http://localhost:39168").statusCode()).isEqualTo(403);
        var wrongPort = get(authorize(clientId, "http://localhost:39168/callback", scopes, true));
        assertThat(wrongPort.statusCode()).isBetween(400, 499);
        assertThat(wrongPort.headers().firstValue("Location")).isEmpty();
        var missingProof = get(authorize(clientId, CALLBACK, scopes, false));
        assertThat(location(missingProof)).startsWith(CALLBACK);
        assertThat(query(location(missingProof)))
                .containsEntry("error", "invalid_request")
                .doesNotContainKey("code");

        var tokens = exchange(clientId, null, code(clientId, scopes));
        assertThat(tokens).containsKeys(ACCESS, ID_TOKEN).doesNotContainKey(REFRESH);
        var info = json(userInfo((String) tokens.get(ACCESS)), 200);
        assertThat(info)
                .containsEntry("preferred_username", USER)
                .containsEntry("email", EMAIL)
                .containsEntry("email_verified", true)
                .containsKey("sub");
        assertThat(userInfo((String) tokens.get(ID_TOKEN)).statusCode()).isEqualTo(401);
        assertThat(get("/userinfo").statusCode()).isEqualTo(401);

        var limited = exchange(clientId, null, code(clientId, List.of(OPENID)));
        assertThat(json(userInfo((String) limited.get(ACCESS)), 200)).containsOnlyKeys("sub");
    }

    @Test
    void publicClientUsesCanonicalBrowserOriginAndKeepsItsExactRedirect() throws Exception {
        String callback = "HTTPS://CLIENT.EXAMPLE.TEST:443/callback";
        String origin = "https://client.example.test";
        var creation = create("public", INFO, List.of(OPENID), callback);
        assertThat(application(creation)).containsEntry("redirectUris", List.of(callback));
        assertThat(preflight(origin).headers().firstValue("Access-Control-Allow-Origin"))
                .hasValue(origin);
        assertThat(preflight(origin + ":80").statusCode()).isEqualTo(403);
    }

    @Test
    void allRegisteredScopesFitInTheStoredConsent() throws Exception {
        var catalog = app.getBean(ResourceScopeCatalog.class);
        var resource = catalog.createResource(administrator, NOTES, "Notes");
        var scopes = IntStream.range(0, 10)
                .mapToObj(index -> "note-" + index + "-" + "s".repeat(92))
                .toList();
        for (String scope : scopes) {
            catalog.createScope(administrator, scope, NOTES, "Read notes", "Read an assigned note collection");
        }
        var creation = create("confidential", NOTES, scopes);
        String client = (String) application(creation).get("clientId");
        String secret = (String) creation.get("clientSecret");
        var tokens = exchange(client, secret, code(client, scopes));
        var verified = introspect(resource, (String) tokens.get(ACCESS));
        assertThat(verified).containsEntry("active", true);
        assertThat(((String) verified.get("scope")).split(" ")).containsExactlyInAnyOrderElementsOf(scopes);
    }

    @Test
    void deactivatedScopeRevokesBeforeAndAfterReopeningAndResourceHasItsOwnAudience() throws Exception {
        var catalog = app.getBean(ResourceScopeCatalog.class);
        var resource = catalog.createResource(administrator, NOTES, "Notes");
        catalog.createScope(administrator, READ_NOTES, NOTES, "读取笔记", "读取应用的笔记数据");
        var scopes = List.of(OPENID, READ_NOTES);
        var creation = create("confidential", NOTES, scopes);
        String client = (String) application(creation).get("clientId");
        String secret = (String) creation.get("clientSecret");
        var tokens = exchange(client, secret, code(client, scopes));
        String access = (String) tokens.get(ACCESS);
        String refresh = (String) tokens.get(REFRESH);
        assertThat(introspect(resource, access)).containsEntry("active", true).containsEntry("aud", List.of(NOTES));
        assertThat(userInfo(access).statusCode()).isEqualTo(401);

        catalog.setScopeEnabled(administrator, READ_NOTES, false);
        assertThat(introspect(resource, access)).containsEntry("active", false);
        assertThat(json(refresh(client, secret, refresh), 400)).containsEntry("error", "invalid_grant");
        catalog.setScopeEnabled(administrator, READ_NOTES, true);
        assertThat(introspect(resource, access)).containsEntry("active", false);
        assertThat(json(refresh(client, secret, refresh), 400)).containsEntry("error", "invalid_grant");
        var fresh = exchange(client, secret, code(client, scopes));
        assertThat(introspect(resource, (String) fresh.get(ACCESS))).containsEntry("active", true);
    }

    @Test
    void routineOverlapWorksAndEmergencyReplacementStopsPriorCredentialsAndGrants() throws Exception {
        var scopes = List.of(OPENID, PROFILE_SCOPE);
        var creation = create("confidential", INFO, scopes);
        var client = application(creation);
        String id = (String) client.get("id");
        String clientId = (String) client.get("clientId");
        String original = (String) creation.get("clientSecret");
        var start = exchange(clientId, original, code(clientId, scopes));
        var rotation = data(json(action(id, "rotate"), 200));
        String successor = (String) rotation.get("clientSecret");
        assertThat(rotation).containsKey("previousValidUntil");
        assertThat(successor).isNotEqualTo(original);
        var renewed = json(refresh(clientId, original, (String) start.get(REFRESH)), 200);
        assertThat(userInfo((String) renewed.get(ACCESS)).statusCode()).isEqualTo(200);

        var emergency = data(json(action(id, "replace-secret"), 200));
        String replacement = (String) emergency.get("clientSecret");
        assertThat(application(emergency)).containsEntry("enabled", false);
        int consentRows = app.getBean(JdbcTemplate.class).update("""
                        update oauth2_authorization_consent set authorities = concat(authorities, ',ROLE_USER')
                        where registered_client_id = ?
                        """, id);
        assertThat(consentRows).isEqualTo(1);
        var consentList = get(AUTHORIZED_APPS);
        assertThat(consentList.statusCode()).isEqualTo(200);
        assertThat(consentList.body())
                .contains(id, "\"scopes\":[\"openid\",\"profile\"]")
                .doesNotContain("ROLE_USER");
        assertThat(userInfo((String) renewed.get(ACCESS)).statusCode()).isEqualTo(401);
        assertThat(refresh(clientId, successor, (String) renewed.get(REFRESH)).statusCode())
                .isEqualTo(401);
        assertThat(data(json(action(id, "enable"), 200))).containsEntry("enabled", true);
        assertThat(refresh(clientId, original, (String) renewed.get(REFRESH)).statusCode())
                .isEqualTo(401);
        assertThat(json(refresh(clientId, replacement, (String) renewed.get(REFRESH)), 400))
                .containsEntry("error", "invalid_grant");
        assertThat(get(APPS).body()).doesNotContain(original, successor, replacement, "clientSecret", "secretHash");
    }

    @Test
    void roleRequiredAtHttpAndSpringPlusMethodBoundary() throws Exception {
        assertThat(get("/api/admin/catalog").statusCode()).isEqualTo(403);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                USER, null, AuthorityUtils.createAuthorityList("ROLE_USER")));
        SecurityContextHolder.setContext(context);
        try {
            assertThatThrownBy(() ->
                            app.getBean(AdminClientCatalogController.class).developers(""))
                    .isInstanceOf(AccessDeniedException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Map<String, Object> create(String profile, String resource, List<String> scopes) throws Exception {
        return create(profile, resource, scopes, CALLBACK);
    }

    private Map<String, Object> create(String profile, String resource, List<String> scopes, String callback)
            throws Exception {
        var input = Map.of(
                "name",
                "Client fixture",
                "profile",
                profile,
                "resourceId",
                resource,
                "redirectUris",
                List.of(callback),
                "scopes",
                scopes);
        var request = request(APPS)
                .header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", csrf())
                .POST(HttpRequest.BodyPublishers.ofString(JSONObjectUtils.toJSONString(input)))
                .build();
        return data(json(send(request), 201));
    }

    private HttpResponse<String> action(String id, String action) throws Exception {
        return send(request(APPS + "/" + id + "/" + action)
                .header("X-CSRF-TOKEN", csrf())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build());
    }

    private String code(String clientId, List<String> scopes) throws Exception {
        String location = location(get(authorize(clientId, CALLBACK, scopes, true)));
        var uri = URI.create(location);
        if (BrowserAuthorizationJourney.CONSENT_PATH.equals(uri.getPath())) {
            String state = query(location).get("state");
            if (scopes.contains(READ_NOTES)) {
                assertThat(get("/api/authorization/consent?state=" + encode(state))
                                .body())
                        .contains("读取应用的笔记数据");
            }
            var form = new StringBuilder(form(Map.of("state", state, "client_id", clientId)));
            for (String scope : scopes) {
                form.append("&scope=").append(encode(scope));
            }
            location = location(send(request("/oauth2/authorize")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("X-CSRF-TOKEN", csrf())
                    .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                    .build()));
        }
        assertThat(location).startsWith(CALLBACK);
        var query = query(location);
        assertThat(query).containsKey("code");
        return query.get("code");
    }

    private String authorize(String clientId, String callback, List<String> scopes, boolean pkce) throws Exception {
        var params = HashMap.<String, String>newHashMap(7);
        params.putAll(Map.of(
                "response_type",
                "code",
                "client_id",
                clientId,
                "redirect_uri",
                callback,
                "scope",
                String.join(" ", scopes),
                "state",
                UUID.randomUUID().toString()));
        if (pkce) {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            params.put("code_challenge_method", "S256");
            params.put("code_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(digest));
        }
        return "/oauth2/authorize?" + form(params);
    }

    private Map<String, Object> exchange(String client, String secret, String code) throws Exception {
        var form = HashMap.<String, String>newHashMap(5);
        form.putAll(Map.of(
                "grant_type", "authorization_code", "code", code, "code_verifier", verifier, "redirect_uri", CALLBACK));
        var request = secret == null
                ? formRequest("/oauth2/token", withClient(form, client)).header("Origin", PUBLIC_ORIGIN)
                : formRequest("/oauth2/token", form).header("Authorization", basic(client, secret));
        var response = send(request.build());
        if (secret == null) {
            assertThat(response.headers().firstValue("Access-Control-Allow-Origin"))
                    .hasValue(PUBLIC_ORIGIN);
        }
        return json(response, 200);
    }

    private HttpResponse<String> preflight(String origin) throws Exception {
        return send(request("/oauth2/token")
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "Content-Type")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build());
    }

    private static Map<String, String> withClient(Map<String, String> fields, String client) {
        fields.put("client_id", client);
        return fields;
    }

    private HttpResponse<String> refresh(String id, String secret, String value) throws Exception {
        return send(formRequest("/oauth2/token", Map.of("grant_type", REFRESH, REFRESH, value))
                .header("Authorization", basic(id, secret))
                .build());
    }

    private Map<String, Object> introspect(ResourceScopeCatalog.IssuedResource resource, String token)
            throws Exception {
        var request = formRequest("/oauth2/introspect", Map.of("token", token))
                .header(
                        "Authorization",
                        basic(
                                resource.resource().introspectionClientId(),
                                resource.secret().value()));
        return json(send(request.build()), 200);
    }

    private HttpResponse<String> userInfo(String token) throws Exception {
        return send(request("/userinfo")
                .header("Authorization", "Bearer " + token)
                .GET()
                .build());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(request(path).GET().build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return browser.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String csrf() throws Exception {
        return (String) json(get("/api/session/csrf"), 200).get("token");
    }

    private HttpRequest.Builder formRequest(String path, Map<String, String> params) {
        return request(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(params)));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + app.getWebServer().getPort() + path))
                .timeout(Duration.ofSeconds(10));
    }

    private static Map<String, Object> json(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        return JSONObjectUtils.parse(response.body());
    }

    private static Map<String, Object> data(Map<String, Object> envelope) throws ParseException {
        assertThat(envelope).containsEntry("success", true);
        return JSONObjectUtils.getJSONObject(envelope, "data");
    }

    private static Map<String, Object> application(Map<String, Object> payload) throws ParseException {
        return JSONObjectUtils.getJSONObject(payload, "application");
    }

    private static String location(HttpResponse<?> response) {
        return response.headers().firstValue("Location").orElseThrow();
    }

    private static String basic(String id, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((id + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(field -> encode(field.getKey()) + "=" + encode(field.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static Map<String, String> query(String uri) {
        var params = HashMap.<String, String>newHashMap(4);
        for (String part : URI.create(uri).getRawQuery().split("&")) {
            int delimiter = part.indexOf('=');
            params.put(
                    part.substring(0, delimiter),
                    URLDecoder.decode(part.substring(delimiter + 1), StandardCharsets.UTF_8));
        }
        return params;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
