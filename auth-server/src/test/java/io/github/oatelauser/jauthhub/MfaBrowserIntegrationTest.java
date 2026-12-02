package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.util.JSONObjectUtils;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class MfaBrowserIntegrationTest {

    private static final String ADMIN = "bootstrap-admin";
    private static final String USER = "remembered-user";
    private static final String MFA = "/api/session/mfa";
    private static final String SETTINGS = "/api/account/mfa";
    private static final String INTERACTION_ID = "interactionId";
    private static final String LOGGED_IN = "/login?authenticated";
    private static final String MANAGE_PROVIDERS = "/api/admin/providers";
    private static final String LOGIN_PROVIDERS = "/api/session/providers";
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int SYMBOL_BITS = 5;
    private static final int STEP_SECONDS = 30;

    @TempDir
    Path scratch;

    private final String password = UUID.randomUUID().toString();
    private final String deployedSecret = UUID.randomUUID().toString();
    private ServletWebServerApplicationContext app;

    @BeforeEach
    void start() throws Exception {
        String hash = new BCryptPasswordEncoder().encode(password);
        Path admin = scratch.resolve("admin.properties");
        Path user = scratch.resolve("user.properties");
        Files.writeString(admin, "username=" + ADMIN + "\npasswordHash=" + hash + "\n");
        Files.writeString(user, "username=" + USER + "\npasswordHash=" + hash + "\n");
        app = (ServletWebServerApplicationContext) SpringApplication.run(
                AuthServerApplication.class,
                "--server.port=0",
                "--jauth.data-dir=" + scratch.toAbsolutePath().toString().replace('\\', '/'),
                "--JAUTH_ADMIN_BOOTSTRAP_FILE=" + admin,
                "--JAUTH_LOCAL_ACCOUNT_FILE=" + user,
                "--JAUTH_ACCOUNT_MAIL_POLICY=no-mail",
                "--JAUTH_GITHUB_CLIENT_ID=deployment-test-client",
                "--JAUTH_GITHUB_CLIENT_SECRET=" + deployedSecret,
                "--spring.main.banner-mode=off");
    }

    @AfterEach
    void stop() {
        if (app != null) {
            app.close();
        }
    }

    @Test
    void administratorRequiresEnrollmentAndCanUseRecoveryCodeOnlyOnce() throws Exception {
        String recovery;
        try (var browser = browser()) {
            assertThat(location(login(browser, ADMIN))).isEqualTo("/auth/mfa/setup");
            assertThat(get(browser, SETTINGS).statusCode()).isEqualTo(401);
            var status = json(get(browser, MFA));
            assertThat(status).containsEntry("stage", "required-setup");
            String id = (String) status.get(INTERACTION_ID);
            recovery = enroll(browser, id);
            assertThat(get(browser, SETTINGS).statusCode()).isEqualTo(401);
            assertThat(json(get(browser, MFA))).containsEntry("stage", "recovery-codes");
            var ready = submit(browser, MFA + "/complete", Map.of(INTERACTION_ID, id));
            assertThat(location(ready)).isEqualTo(LOGGED_IN);
            assertThat(ready.headers().allValues("Set-Cookie")).noneMatch(cookie -> cookie.contains("Max-Age="));
            assertThat(json(get(browser, SETTINGS))).containsEntry("enrolled", true);
            assertThat(get(browser, "/api/admin/catalog").statusCode()).isEqualTo(200);
        }
        try (var browser = browser()) {
            assertThat(location(login(browser, ADMIN))).isEqualTo("/auth/mfa");
            assertThat(get(browser, SETTINGS).statusCode()).isEqualTo(401);
            assertThat(location(verifyRecovery(browser, recovery))).isEqualTo(LOGGED_IN);
        }
        try (var browser = browser()) {
            assertThat(location(login(browser, ADMIN))).isEqualTo("/auth/mfa");
            assertThat(location(verifyRecovery(browser, recovery))).contains("error=bad_code");
            assertThat(get(browser, SETTINGS).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void rememberedUserGetsPersistentCookieAndStaleSecurityVersionCannotAccessAccounts() throws Exception {
        try (var browser = browser()) {
            var signedIn = login(browser, USER);
            assertThat(location(signedIn)).isEqualTo(LOGGED_IN);
            assertThat(signedIn.headers().allValues("Set-Cookie"))
                    .anyMatch(header -> header.contains("Max-Age=2592000"));
            assertThat(get(browser, SETTINGS).statusCode()).isEqualTo(200);
            app.getBean(JdbcTemplate.class)
                    .update(
                            "update jauth_local_account set security_version = security_version + 1 where username = ?",
                            USER);
            assertThat(get(browser, SETTINGS).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void administratorCanChangeLoginProvidersWithoutRestartWhileDeploymentRemainsReadOnly() throws Exception {
        try (var admin = browser();
                var visitor = browser()) {
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(401);
            assertThat(get(visitor, LOGIN_PROVIDERS).body()).contains("GitHub").doesNotContain("google");
            assertThat(location(login(admin, ADMIN))).isEqualTo("/auth/mfa/setup");
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(401);
            String id = (String) json(get(admin, MFA)).get(INTERACTION_ID);
            enroll(admin, id);
            assertThat(location(submit(admin, MFA + "/complete", Map.of(INTERACTION_ID, id))))
                    .isEqualTo(LOGGED_IN);

            var listing = get(admin, MANAGE_PROVIDERS);
            assertThat(listing.statusCode()).isEqualTo(200);
            assertThat(listing.body())
                    .contains("deployment", "deployment-test-client")
                    .doesNotContain(deployedSecret, "clientSecret");
            var readOnly = providerJson(
                    admin, MANAGE_PROVIDERS + "/github/enabled", "PUT", Map.of("expectedVersion", 0, "enabled", false));
            assertThat(readOnly.statusCode()).isEqualTo(409);
            assertThat(json(readOnly)).containsEntry("code", "config_readonly");

            String vendorSecret = UUID.randomUUID().toString();
            var newGoogle = Map.of(
                    "id",
                    "google",
                    "kind",
                    "google",
                    "displayName",
                    "Office Google",
                    "clientId",
                    "office-client",
                    "clientSecret",
                    vendorSecret,
                    "enabled",
                    true,
                    "trustVerifiedEmail",
                    true);
            var created = providerJson(admin, MANAGE_PROVIDERS, "POST", newGoogle);
            assertThat(created.statusCode()).isEqualTo(201);
            assertThat(created.body())
                    .contains("Office Google", "database")
                    .doesNotContain(vendorSecret, "clientSecret");
            var provider = JSONObjectUtils.getJSONObject(json(created), "data");
            assertThat(get(visitor, LOGIN_PROVIDERS).body()).contains("GitHub", "Office Google");
            var start = get(visitor, "/oauth2/authorization/google");
            assertThat(location(start))
                    .startsWith("https://accounts.google.com/")
                    .contains("code_challenge_method=S256")
                    .doesNotContain(vendorSecret);

            int version = ((Number) provider.get("version")).intValue();
            String toggle = MANAGE_PROVIDERS + "/google/enabled";
            assertThat(providerJson(admin, toggle, "PUT", Map.of("expectedVersion", version + 1, "enabled", false))
                            .statusCode())
                    .isEqualTo(409);
            assertThat(providerJson(admin, toggle, "PUT", Map.of("expectedVersion", version, "enabled", false))
                            .statusCode())
                    .isEqualTo(200);
            assertThat(get(visitor, LOGIN_PROVIDERS).body()).contains("GitHub").doesNotContain("Office Google");
            assertThat(get(visitor, "/oauth2/authorization/google").statusCode())
                    .isEqualTo(403);
        }
    }

    private HttpResponse<String> providerJson(HttpClient browser, String path, String method, Map<String, ?> input)
            throws Exception {
        var csrf = json(get(browser, "/api/session/csrf"));
        var request = request(path)
                .header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", (String) csrf.get("token"))
                .method(method, HttpRequest.BodyPublishers.ofString(JSONObjectUtils.toJSONString(input)))
                .build();
        return browser.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String enroll(HttpClient browser, String id) throws Exception {
        assertThat(submit(browser, MFA + "/setup", Map.of(INTERACTION_ID, "stale"))
                        .statusCode())
                .isEqualTo(409);
        var prepared = submit(browser, MFA + "/setup", Map.of(INTERACTION_ID, id));
        assertThat(prepared.headers().firstValue("Cache-Control")).hasValue("no-store");
        var setup = json(prepared);
        String seed = (String) setup.get("secret");
        String code = TotpCodes.forStep(decodeBase32(seed), Instant.now().getEpochSecond() / STEP_SECONDS);
        var fields = Map.of(INTERACTION_ID, id, "setupId", (String) setup.get("setupId"), "code", code);
        var response = submit(browser, MFA + "/enroll", fields);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(submit(browser, MFA + "/enroll", fields).statusCode()).isEqualTo(409);
        var codes = (List<?>) json(response).get("recoveryCodes");
        assertThat(codes).isNotEmpty();
        return (String) codes.getFirst();
    }

    private HttpResponse<String> login(HttpClient browser, String username) throws Exception {
        return submit(
                browser, "/api/session/login", Map.of("username", username, "password", password, "remember", "true"));
    }

    private HttpResponse<String> verifyRecovery(HttpClient browser, String recovery) throws Exception {
        String id = (String) json(get(browser, MFA)).get(INTERACTION_ID);
        return submit(browser, MFA + "/verify", Map.of(INTERACTION_ID, id, "code", recovery, "method", "recovery"));
    }

    private HttpResponse<String> get(HttpClient browser, String path) throws Exception {
        return browser.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> submit(HttpClient browser, String path, Map<String, String> fields) throws Exception {
        var csrf = json(get(browser, "/api/session/csrf"));
        var form = new HashMap<>(fields);
        form.put((String) csrf.get("parameterName"), (String) csrf.get("token"));
        String body = form.entrySet().stream()
                .map(field -> encode(field.getKey()) + "=" + encode(field.getValue()))
                .collect(Collectors.joining("&"));
        var post = request(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return browser.send(post, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + app.getWebServer().getPort() + path))
                .timeout(Duration.ofSeconds(10));
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String location(HttpResponse<?> response) {
        return response.headers().firstValue("Location").orElseThrow();
    }

    private static Map<String, Object> json(HttpResponse<String> response) throws Exception {
        return JSONObjectUtils.parse(response.body());
    }

    private static byte[] decodeBase32(String value) {
        byte[] result = new byte[value.length() * SYMBOL_BITS / Byte.SIZE];
        int buffer = 0;
        int bits = 0;
        int index = 0;
        for (int offset = 0; offset < value.length(); offset++) {
            buffer = (buffer << SYMBOL_BITS) | BASE32.indexOf(value.charAt(offset));
            bits += SYMBOL_BITS;
            if (bits >= Byte.SIZE) {
                bits -= Byte.SIZE;
                result[index++] = (byte) (buffer >>> bits);
            }
        }
        return result;
    }
}
