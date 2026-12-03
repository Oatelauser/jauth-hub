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
import java.util.ArrayList;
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
    private static final String RECOVERY = "/api/session/password-recovery";
    private static final String SECURITY = "/api/account/security";
    private static final String ADMIN_ACCOUNTS = "/api/admin/accounts/";
    private static final String DELETION = "/api/account/deletion";
    private static final String AUDIT = "/api/admin/audit";
    private static final String SIGNUP_POLICY = "/api/admin/signup-policy";
    private static final String LOCAL_REGISTRATION = "/api/session/registration";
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
        startApplication();
    }

    private void startApplication(String... overrides) {
        var args = new ArrayList<>(List.of(
                "--server.port=0",
                "--jauth.data-dir=" + scratch.toAbsolutePath().toString().replace('\\', '/'),
                "--JAUTH_ADMIN_BOOTSTRAP_FILE=" + scratch.resolve("admin.properties"),
                "--JAUTH_LOCAL_ACCOUNT_FILE=" + scratch.resolve("user.properties"),
                "--JAUTH_ACCOUNT_MAIL_POLICY=no-mail",
                "--JAUTH_GITHUB_CLIENT_ID=deployment-test-client",
                "--JAUTH_GITHUB_CLIENT_SECRET=" + deployedSecret,
                "--spring.main.banner-mode=off"));
        args.addAll(List.of(overrides));
        app = (ServletWebServerApplicationContext)
                SpringApplication.run(AuthServerApplication.class, args.toArray(String[]::new));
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
    void administratorCanEnrollAndMustThenVerifyWhenMandatoryEnrollmentIsDisabled() throws Exception {
        stop();
        startApplication("--JAUTH_ADMIN_MFA_REQUIRED=false");
        String recovery;
        try (var admin = browser()) {
            var signedIn = login(admin, ADMIN);
            assertThat(location(signedIn)).isEqualTo(LOGGED_IN);
            assertThat(signedIn.headers().allValues("Set-Cookie")).noneMatch(cookie -> cookie.contains("Max-Age="));
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(200);
            assertThat(json(get(admin, SETTINGS))).containsEntry("enrolled", false);

            var setup = submit(admin, SETTINGS + "/start", Map.of("password", password));
            assertThat(location(setup)).isEqualTo("/auth/mfa/setup");
            var interaction = json(get(admin, MFA));
            assertThat(interaction).containsEntry("stage", "setup");
            String id = (String) interaction.get(INTERACTION_ID);
            recovery = enroll(admin, id);
            assertThat(location(submit(admin, MFA + "/complete", Map.of(INTERACTION_ID, id))))
                    .isEqualTo("/account/connections");
            assertThat(json(get(admin, SETTINGS))).containsEntry("enrolled", true);
        }
        try (var admin = browser()) {
            assertThat(location(login(admin, ADMIN))).isEqualTo("/auth/mfa");
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(401);
            assertThat(location(verifyRecovery(admin, recovery))).isEqualTo(LOGGED_IN);
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void reEnablingMandatoryMfaRejectsExistingPasswordOnlyAdministratorSession() throws Exception {
        stop();
        startApplication("--JAUTH_ADMIN_MFA_REQUIRED=false");
        try (var admin = browser();
                var member = browser()) {
            assertThat(location(login(admin, ADMIN))).isEqualTo(LOGGED_IN);
            assertThat(location(login(member, USER))).isEqualTo(LOGGED_IN);
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(200);

            stop();
            startApplication();
            assertThat(get(admin, MANAGE_PROVIDERS).statusCode()).isEqualTo(401);
            assertThat(get(member, SETTINGS).statusCode()).isEqualTo(200);
            assertThat(location(login(admin, ADMIN))).isEqualTo("/auth/mfa/setup");
        }
    }

    @Test
    void administratorsChangeSignupIndependentlyAfterCompletingMfa() throws Exception {
        try (var admin = browser();
                var member = browser();
                var visitor = browser()) {
            assertThat(get(visitor, SIGNUP_POLICY).statusCode()).isEqualTo(401);
            assertThat(location(login(member, USER))).isEqualTo(LOGGED_IN);
            assertThat(get(member, SIGNUP_POLICY).statusCode()).isEqualTo(403);
            assertThat(location(login(admin, ADMIN))).isEqualTo("/auth/mfa/setup");
            assertThat(get(admin, SIGNUP_POLICY).statusCode()).isEqualTo(401);
            String interaction = (String) json(get(admin, MFA)).get(INTERACTION_ID);
            enroll(admin, interaction);
            assertThat(location(submit(admin, MFA + "/complete", Map.of(INTERACTION_ID, interaction))))
                    .isEqualTo(LOGGED_IN);

            var initial = get(admin, SIGNUP_POLICY);
            assertThat(initial.headers().firstValue("Cache-Control")).hasValue("no-store");
            var initialPolicy = JSONObjectUtils.getJSONObject(json(initial), "data");
            assertThat(initialPolicy).containsEntry("emailRequired", false).containsEntry("developersOpen", false);
            var signup = JSONObjectUtils.getJSONObject(initialPolicy, "signup");
            assertThat(JSONObjectUtils.getJSONObject(signup, "local")).containsEntry("enabled", false);
            assertThat(JSONObjectUtils.getJSONObject(signup, "external")).containsEntry("enabled", false);
            var noCsrf = request(SIGNUP_POLICY)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(
                            "{\"kind\":\"local\",\"enabled\":true,\"expectedVersion\":0}"))
                    .build();
            assertThat(admin.send(noCsrf, HttpResponse.BodyHandlers.discarding())
                            .statusCode())
                    .isEqualTo(403);

            var stale = providerJson(
                    admin, SIGNUP_POLICY, "PUT", Map.of("expectedVersion", 1, "kind", "local", "enabled", true));
            assertThat(stale.statusCode()).isEqualTo(409);
            var update = providerJson(
                    admin, SIGNUP_POLICY, "PUT", Map.of("expectedVersion", 0, "kind", "local", "enabled", true));
            assertThat(update.statusCode()).isEqualTo(200);
            var policy = JSONObjectUtils.getJSONObject(JSONObjectUtils.getJSONObject(json(update), "data"), "signup");
            assertThat(JSONObjectUtils.getJSONObject(policy, "local")).containsEntry("enabled", true);
            assertThat(JSONObjectUtils.getJSONObject(policy, "external")).containsEntry("enabled", false);
            assertThat(json(get(visitor, LOCAL_REGISTRATION))).containsEntry("enabled", true);
            assertThat(submit(visitor, LOCAL_REGISTRATION, Map.of("username", "new-local", "password", password))
                            .statusCode())
                    .isEqualTo(201);
            var close = providerJson(
                    admin, SIGNUP_POLICY, "PUT", Map.of("expectedVersion", 1, "kind", "local", "enabled", false));
            assertThat(close.statusCode()).isEqualTo(200);
            assertThat(json(get(visitor, LOCAL_REGISTRATION))).containsEntry("enabled", false);
            assertThat(submit(visitor, LOCAL_REGISTRATION, Map.of("username", "late-local", "password", password))
                            .statusCode())
                    .isEqualTo(403);
            var external = providerJson(
                    admin, SIGNUP_POLICY, "PUT", Map.of("expectedVersion", 2, "kind", "external", "enabled", true));
            assertThat(external.statusCode()).isEqualTo(200);
            assertThat(json(get(visitor, LOCAL_REGISTRATION))).containsEntry("enabled", false);
            assertThat(get(admin, AUDIT).body())
                    .contains("signup.local.opened", "signup.local.closed", "signup.external.opened");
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
    void administratorIssuesIntranetResetAndOldSessionsCannotContinue() throws Exception {
        String target = ADMIN_ACCOUNTS + "recovery-target?username=" + USER;
        try (var admin = browser();
                var user = browser();
                var reset = browser()) {
            assertThat(json(get(reset, RECOVERY)))
                    .containsEntry("mode", "intranet")
                    .containsEntry("available", true);
            assertThat(get(admin, target).statusCode()).isEqualTo(401);
            assertThat(location(login(user, USER))).isEqualTo(LOGGED_IN);
            assertThat(get(user, target).statusCode()).isEqualTo(403);
            assertThat(location(login(admin, ADMIN))).isEqualTo("/auth/mfa/setup");
            String interaction = (String) json(get(admin, MFA)).get(INTERACTION_ID);
            enroll(admin, interaction);
            assertThat(location(submit(admin, MFA + "/complete", Map.of(INTERACTION_ID, interaction))))
                    .isEqualTo(LOGGED_IN);

            var account = JSONObjectUtils.getJSONObject(json(get(admin, target)), "data");
            assertThat(account)
                    .containsEntry("username", USER)
                    .containsEntry("hasPassword", true)
                    .containsEntry("intranetRecovery", true);
            String resetPath = ADMIN_ACCOUNTS + account.get("id") + "/password-recovery";
            assertThat(providerJson(admin, resetPath, "POST", Map.of("confirmed", false))
                            .statusCode())
                    .isEqualTo(400);
            var issue = providerJson(admin, resetPath, "POST", Map.of("confirmed", true));
            assertThat(issue.statusCode()).isEqualTo(200);
            assertThat(issue.headers().firstValue("Cache-Control")).contains("no-store");
            String proof = JSONObjectUtils.getString(JSONObjectUtils.getJSONObject(json(issue), "data"), "token");
            var newPassword = UUID.randomUUID().toString();
            var replacement = Map.of("token", proof, "newPassword", newPassword);
            assertThat(json(submit(reset, RECOVERY + "/complete", replacement))).containsEntry("status", "changed");
            assertThat(json(submit(reset, RECOVERY + "/complete", replacement)))
                    .containsEntry("code", "invalid_challenge");
            assertThat(get(reset, SECURITY).statusCode()).isEqualTo(401);
            assertThat(get(user, SECURITY).statusCode()).isEqualTo(401);
            assertThat(location(login(user, USER))).isNotEqualTo(LOGGED_IN);
            assertThat(location(submit(user, "/api/session/login", Map.of("username", USER, "password", newPassword))))
                    .isEqualTo(LOGGED_IN);
        }
    }

    @Test
    void passwordChangeRequiresCurrentPasswordAndEndsAllBrowserSessions() throws Exception {
        try (var current = browser();
                var second = browser()) {
            assertThat(location(login(current, USER))).isEqualTo(LOGGED_IN);
            assertThat(location(login(second, USER))).isEqualTo(LOGGED_IN);
            var path = "/api/account/password";
            var replacement = UUID.randomUUID().toString();
            assertThat(json(submit(current, path, Map.of("currentPassword", "wrong", "newPassword", replacement))))
                    .containsEntry("code", "invalid_current_password");
            assertThat(json(get(current, SECURITY))).containsEntry("hasPassword", true);
            assertThat(json(submit(current, path, Map.of("currentPassword", password, "newPassword", replacement))))
                    .containsEntry("status", "changed");
            assertThat(get(current, SECURITY).statusCode()).isEqualTo(401);
            assertThat(get(second, SECURITY).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void memberAppliesThenAdministratorRevokesAndCompletesDeletion() throws Exception {
        try (var admin = browser();
                var user = browser()) {
            assertThat(get(user, DELETION).statusCode()).isEqualTo(401);
            assertThat(location(login(user, USER))).isEqualTo(LOGGED_IN);
            assertThat(get(user, AUDIT).statusCode()).isEqualTo(403);
            assertThat(providerJson(user, DELETION, "POST", Map.of("confirmed", false))
                            .statusCode())
                    .isEqualTo(400);
            assertThat(json(providerJson(user, DELETION, "POST", Map.of("confirmed", true)))
                            .get("data")
                            .toString())
                    .contains("REQUESTED");
            assertThat(get(user, SECURITY).statusCode()).isEqualTo(200);

            assertThat(location(login(admin, ADMIN))).isEqualTo("/auth/mfa/setup");
            String interaction = (String) json(get(admin, MFA)).get(INTERACTION_ID);
            enroll(admin, interaction);
            assertThat(location(submit(admin, MFA + "/complete", Map.of(INTERACTION_ID, interaction))))
                    .isEqualTo(LOGGED_IN);
            String id = app.getBean(JdbcTemplate.class)
                    .queryForObject("select id from jauth_local_account where username = ?", String.class, USER);
            assertThat(get(admin, "/api/admin/accounts?deletionState=REQUESTED").body())
                    .contains(id);
            String target = ADMIN_ACCOUNTS + id;
            assertThat(providerJson(admin, target + "/deletion/begin", "POST", Map.of("confirmed", true))
                            .statusCode())
                    .isEqualTo(200);
            assertThat(get(user, SECURITY).statusCode()).isEqualTo(401);
            assertThat(providerJson(admin, target + "/enable", "POST", Map.of("confirmed", true))
                            .statusCode())
                    .isEqualTo(409);
            assertThat(providerJson(admin, target + "/deletion/complete", "POST", Map.of("confirmed", true))
                            .statusCode())
                    .isEqualTo(200);
            assertThat(get(admin, target).body()).contains(id, "COMPLETED").doesNotContain(USER);
            assertThat(get(admin, AUDIT + "?targetAccountId=" + id).body())
                    .contains("account.deletion_requested", "account.deletion_started", "account.deleted");
            assertThat(get(admin, AUDIT + "?cursor=invalid").statusCode()).isEqualTo(400);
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
