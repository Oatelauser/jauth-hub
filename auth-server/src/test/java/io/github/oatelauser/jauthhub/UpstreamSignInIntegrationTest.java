package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.InetSocketAddress;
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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

class UpstreamSignInIntegrationTest {

    private static final String GITHUB = "github";
    private static final String GOOGLE = "google";
    private static final String LOCAL_USERNAME = "seed-local";
    private static final String SIGNUP = "/api/session/external-signup";
    private static final String LOCAL_SIGNUP = "/api/session/registration";
    private static final String POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";
    private static final String CONNECTIONS = "/api/account/upstream";
    private static final String CALLBACK = "/login/oauth2/code/";
    private static final String DOWNSTREAM_CALLBACK = "http://localhost:8081/login/oauth2/code/jauth";
    private static final ThreadLocal<ClientRegistrationRepository> REGISTRATIONS = new ThreadLocal<>();
    private static final ThreadLocal<TestMailbox> MAIL = new ThreadLocal<>();

    @TempDir
    Path scratch;

    private final String password = UUID.randomUUID().toString();
    private final TestMailbox mailbox = new TestMailbox();
    private ServletWebServerApplicationContext app;
    private ProviderFixture provider;
    private boolean postgres;

    @AfterEach
    void close() {
        if (app != null) {
            try {
                if (postgres) {
                    app.getBean(Flyway.class).clean();
                }
            } finally {
                app.close();
            }
        }
        if (provider != null) {
            provider.close();
        }
    }

    @Test
    void githubOffersExplicitBindingThenSignsInTheSameLocalAccount() throws Exception {
        startWeb(false);
        try (HttpClient browser = browser()) {
            assertThat(get(browser, "/api/session/providers").body())
                    .contains("GitHub", "Google")
                    .doesNotContain("secret");
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
            assertThat(post(
                                    browser,
                                    "/api/session/login",
                                    withCsrf(browser, Map.of("username", LOCAL_USERNAME, "password", password)))
                            .statusCode())
                    .isEqualTo(303);
            assertThat(get(browser, "/oauth2/authorization/" + GITHUB).statusCode())
                    .isEqualTo(403);
            assertThat(post(browser, CONNECTIONS + "/github/bind", Map.of("password", password))
                            .statusCode())
                    .isEqualTo(403);
            assertThat(location(post(
                            browser, CONNECTIONS + "/github/bind", withCsrf(browser, Map.of("password", "incorrect")))))
                    .contains("error=password");
            assertThat(location(post(
                            browser, CONNECTIONS + "/github/bind", withCsrf(browser, Map.of("password", password)))))
                    .isEqualTo("/oauth2/authorization/github");
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .contains("bound=github");
            assertThat(get(browser, CONNECTIONS).body()).contains("\"bound\":true");
        }
        try (HttpClient browser = browser()) {
            var initial = begin(browser, GITHUB);
            assertThat(location(complete(browser, initial, false))).isEqualTo("/login?authenticated");
            assertThat(get(browser, CONNECTIONS).body()).contains("\"bound\":true");
            assertThat(get(browser, CALLBACK + GITHUB + "?code=replayed&state=" + encode(initial.get("state")))
                            .headers()
                            .firstValue("Location"))
                    .isPresent();
            assertThat(accountCount()).isEqualTo(1);
            assertThat(post(browser, CONNECTIONS + "/github/unbind", Map.of()).statusCode())
                    .isEqualTo(403);
            assertThat(location(post(browser, CONNECTIONS + "/github/unbind", withCsrf(browser, Map.of()))))
                    .isEqualTo("/login?identity=unlinked");
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/register/external");
        }
    }

    @Test
    void googleValidatesNonceAndRequiresExplicitSignupInNoMailMode() throws Exception {
        startWeb(true);
        try (HttpClient browser = browser()) {
            assertThat(location(complete(browser, begin(browser, GOOGLE), true)))
                    .contains("upstream=error");
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(404);
            String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
            assertThat(location(get(browser, downstreamAuthorization(verifier))))
                    .isEqualTo("/login");
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/register/external");
            String previousConfirmation = confirmation(browser);
            assertThat(location(complete(browser, begin(browser, GOOGLE), false)))
                    .isEqualTo("/register/external");
            assertThat(get(browser, SIGNUP).body()).contains("\"eligibility\":\"ready\"");
            var stale = withCsrf(browser, Map.of("username", "new-local", "confirmationId", previousConfirmation));
            assertThat(location(post(browser, SIGNUP, stale))).contains("error=expired");
            assertThat(location(post(browser, SIGNUP + "/cancel", stale))).contains("error=expired");
            assertThat(accountCount()).isEqualTo(1);
            assertThat(post(browser, SIGNUP, Map.of("username", "new-local")).statusCode())
                    .isEqualTo(403);
            var resume = location(post(
                    browser,
                    SIGNUP,
                    withCsrf(browser, Map.of("username", "new-local", "confirmationId", confirmation(browser)))));
            assertThat(resume).isEqualTo("/oauth2/authorize?jauth_continue");
            var consent = URI.create(location(get(browser, resume)));
            assertThat(consent.getPath()).isEqualTo("/oauth/consent");
            var state = readForm(consent.getRawQuery()).get("state");
            var approval = postForm(
                    browser,
                    "/oauth2/authorize",
                    form(withCsrf(browser, Map.of("state", state, "client_id", "example-web")))
                            + "&scope=openid&scope=example.read");
            var callback = URI.create(location(approval));
            assertThat(callback.getPath()).isEqualTo("/login/oauth2/code/jauth");
            var returned = readForm(callback.getRawQuery());
            assertThat(returned).containsKey("code").containsEntry("state", "downstream-state");
            var token = exchange(browser, returned.get("code"), verifier);
            assertThat(token.statusCode()).isEqualTo(200);
            assertThat(JSONObjectUtils.parse(token.body())).containsKeys("access_token", "id_token");
            assertThat(accountCount()).isEqualTo(2);
            assertThat(get(browser, CONNECTIONS).body()).contains("\"canConfirmWithPassword\":false");
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(404);
            assertThat(location(post(browser, CONNECTIONS + "/google/unbind", withCsrf(browser, Map.of()))))
                    .contains("error=last_method");
            assertThat(location(post(browser, CONNECTIONS + "/github/bind", withCsrf(browser, Map.of()))))
                    .isEqualTo("/oauth2/authorization/github");
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .contains("bound=github");
            assertThat(location(post(browser, CONNECTIONS + "/google/unbind", withCsrf(browser, Map.of()))))
                    .isEqualTo("/login?identity=unlinked");
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/login?authenticated");
        }
    }

    @Test
    void wrongStateCannotCreateProofAndClosedSignupCannotCreateAnAccount() throws Exception {
        startWeb(false);
        try (HttpClient browser = browser()) {
            assertThat(location(get(browser, CALLBACK + GITHUB + "?code=wrong&state=wrong")))
                    .contains("upstream=error");
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(404);
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/register/external");
            assertThat(get(browser, SIGNUP).body()).contains("\"eligibility\":\"closed\"");
            String confirmationId = confirmation(browser);
            assertThat(location(post(
                            browser,
                            SIGNUP,
                            withCsrf(browser, Map.of("username", "blocked", "confirmationId", confirmationId)))))
                    .contains("error=unavailable");
            assertThat(accountCount()).isEqualTo(1);
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
            assertThat(location(post(
                            browser, SIGNUP + "/cancel", withCsrf(browser, Map.of("confirmationId", confirmationId)))))
                    .isEqualTo("/login");
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(404);
        }
    }

    @Test
    void githubRequiresEmailProofInTheBrowserThatStartedSignup() throws Exception {
        startWeb(true, "verified-email");
        verifyGithubSignup();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void postgresCreatesAndConsumesTheProofInOneSignupTransaction() throws Exception {
        postgres = true;
        startWeb(true, "verified-email");
        verifyGithubSignup();
    }

    private void verifyGithubSignup() throws Exception {
        try (HttpClient browser = browser();
                HttpClient other = browser()) {
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/register/external");
            assertThat(get(browser, SIGNUP).body()).contains("\"eligibility\":\"verified_email_required\"");
            String confirmationId = confirmation(browser);
            String address = "github-signup@example.test";
            var draft = Map.of("username", "new-github-user", "email", address, "confirmationId", confirmationId);
            assertThat(location(post(browser, SIGNUP, withCsrf(browser, draft))))
                    .isEqualTo("/register/external");
            assertThat(get(browser, SIGNUP).body())
                    .contains("\"emailState\":\"sent\"", "g***@example.test")
                    .doesNotContain(address);
            assertThat(accountCount()).isEqualTo(1);
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
            String token = submittedEmailToken(address);
            assertThat(get(browser, SIGNUP).body()).doesNotContain(token);

            assertThat(location(complete(other, begin(other, GITHUB), false))).isEqualTo("/register/external");
            String alternate = confirmation(other);
            var wrongBrowser = Map.of("confirmationId", alternate, "token", token);
            assertThat(location(post(other, SIGNUP + "/verify", withCsrf(other, wrongBrowser))))
                    .contains("error=expired");

            var proof = Map.of("confirmationId", confirmationId, "token", token);
            assertThat(post(browser, SIGNUP + "/verify", proof).statusCode()).isEqualTo(403);
            var verified = post(browser, SIGNUP + "/verify", withCsrf(browser, proof));
            assertThat(location(verified)).isEqualTo("/login?authenticated");
            assertThat(verified.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(accountCount()).isEqualTo(2);
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(404);
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(200);
            assertThat(jdbc().queryForObject(
                                    "select verified_email from jauth_local_account where username = ?",
                                    String.class,
                                    "new-github-user"))
                    .isEqualTo(address);
            assertThat(location(post(browser, SIGNUP + "/verify", withCsrf(browser, proof))))
                    .contains("error=expired");
        }
    }

    @Test
    void sharesMailCooldownAndAcceptsOnlyTheAcknowledgedResend() throws Exception {
        startWeb(true, "verified-email");
        try (HttpClient browser = browser();
                HttpClient local = browser()) {
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/register/external");
            String id = confirmation(browser);
            String address = "cooldown@example.test";
            var draft = Map.of("confirmationId", id, "username", "email-retry-user", "email", address);
            var localSignup = Map.of("username", "local-cooldown", "email", address, "password", password);
            assertThat(post(local, LOCAL_SIGNUP, withCsrf(local, localSignup)).statusCode())
                    .isEqualTo(202);
            var localMail = mailbox.latest().get();
            assertThat(location(post(browser, SIGNUP, withCsrf(browser, draft))))
                    .contains("error=mail_cooldown");
            assertThat(mailbox.latest().get()).isSameAs(localMail);

            releaseCooldown(address);
            mailbox.failure().set(true);
            assertThat(location(post(browser, SIGNUP, withCsrf(browser, draft))))
                    .contains("error=mail_unavailable");
            assertThat(get(browser, SIGNUP).body()).contains("\"emailState\":\"retry\"");
            var expiry = externalProofExpiry(id);
            String unacknowledged = submittedEmailToken(address);
            var oldProof = Map.of("confirmationId", id, "token", unacknowledged);
            assertThat(location(post(browser, SIGNUP + "/verify", withCsrf(browser, oldProof))))
                    .contains("error=expired");
            assertThat(accountCount()).isEqualTo(1);
            assertThat(location(post(browser, SIGNUP + "/resend", withCsrf(browser, Map.of("confirmationId", id)))))
                    .contains("error=mail_cooldown");

            releaseCooldown(address);
            mailbox.failure().set(false);
            assertThat(location(post(browser, SIGNUP + "/resend", withCsrf(browser, Map.of("confirmationId", id)))))
                    .isEqualTo("/register/external");
            assertThat(externalProofExpiry(id)).isEqualTo(expiry);
            String current = submittedEmailToken(address);
            assertThat(current).isNotEqualTo(unacknowledged);
            var sent = mailbox.latest().get();
            assertThat(post(local, LOCAL_SIGNUP, withCsrf(local, localSignup)).statusCode())
                    .isEqualTo(202);
            assertThat(mailbox.latest().get()).isSameAs(sent);
            assertThat(location(post(browser, SIGNUP + "/verify", withCsrf(browser, oldProof))))
                    .contains("error=expired");
            assertThat(get(browser, SIGNUP).body()).contains("\"emailState\":\"sent\"");
            var validProof = Map.of("confirmationId", id, "token", current);
            assertThat(location(post(browser, SIGNUP + "/verify", withCsrf(browser, validProof))))
                    .isEqualTo("/login?authenticated");
            assertThat(accountCount()).isEqualTo(2);
        }
    }

    @Test
    void verifiedEmailConflictDoesNotCreateOrBindAnAccount() throws Exception {
        startWeb(true, "verified-email");
        try (HttpClient browser = browser()) {
            String address = "existing@example.test";
            jdbc().update(
                            "update jauth_local_account set verified_email = ? where username = ?",
                            address,
                            LOCAL_USERNAME);
            assertThat(location(complete(browser, begin(browser, GITHUB), false)))
                    .isEqualTo("/register/external");
            String id = confirmation(browser);
            var draft = Map.of("confirmationId", id, "username", "verified-conflict-user", "email", address);
            assertThat(location(post(browser, SIGNUP, withCsrf(browser, draft))))
                    .isEqualTo("/register/external");
            var proof = Map.of("confirmationId", id, "token", submittedEmailToken(address));
            assertThat(location(post(browser, SIGNUP + "/verify", withCsrf(browser, proof))))
                    .contains("error=conflict");
            assertThat(accountCount()).isEqualTo(1);
            assertThat(jdbc().queryForObject("select count(*) from jauth_upstream_identity", Integer.class))
                    .isZero();
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(401);
        }
    }

    private void releaseCooldown(String address) {
        jdbc().update(
                        "update jauth_registration_mail_cooldown set requested_at = ? where email = ?",
                        OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(2),
                        address);
    }

    private OffsetDateTime externalProofExpiry(String confirmation) {
        return jdbc().queryForObject(
                        "select expires_at from jauth_external_signup_pending where confirmation_id = ?",
                        OffsetDateTime.class,
                        confirmation);
    }

    private String submittedEmailToken(String address) {
        SimpleMailMessage message = mailbox.latest().get();
        assertThat(message).isNotNull();
        assertThat(message.getTo()).containsExactly(address);
        return message.getText()
                .lines()
                .filter(line -> line.contains("/register/external#token="))
                .map(URI::create)
                .map(uri -> uri.getFragment().substring("token=".length()))
                .findFirst()
                .orElseThrow();
    }

    private void startWeb(boolean signupEnabled) throws Exception {
        startWeb(signupEnabled, "no-mail");
    }

    private void startWeb(boolean signupEnabled, String policy) throws Exception {
        provider = new ProviderFixture();
        REGISTRATIONS.set(
                new InMemoryClientRegistrationRepository(provider.registration(GITHUB), provider.registration(GOOGLE)));
        MAIL.set(mailbox);
        Path properties = scratch.resolve("local-account.properties");
        Files.writeString(
                properties,
                "username=" + LOCAL_USERNAME + "\npasswordHash=" + new BCryptPasswordEncoder().encode(password) + "\n");
        SpringApplication boot = new SpringApplication(AuthServerApplication.class, TestRegistrations.class);
        try {
            var options = new ArrayList<>(List.of(
                    "--server.port=0",
                    "--jauth.data-dir=" + scratch.toAbsolutePath().toString().replace('\\', '/'),
                    "--JAUTH_LOCAL_ACCOUNT_FILE=" + properties,
                    "--JAUTH_EXTERNAL_SIGNUP_ENABLED=" + signupEnabled,
                    "--JAUTH_LOCAL_SIGNUP_ENABLED=" + "verified-email".equals(policy),
                    "--JAUTH_ACCOUNT_MAIL_POLICY=" + policy,
                    "--JAUTH_MAIL_FROM=identity@example.test",
                    "--JAUTH_WEB_CLIENT_SECRET_HASH={bcrypt}" + new BCryptPasswordEncoder().encode(password),
                    "--JAUTH_RESOURCE_CLIENT_SECRET_HASH={bcrypt}"
                            + new BCryptPasswordEncoder()
                                    .encode(UUID.randomUUID().toString()),
                    "--spring.main.banner-mode=off"));
            if (postgres) {
                configurePostgres(options);
            }
            app = (ServletWebServerApplicationContext) boot.run(options.toArray(String[]::new));
        } finally {
            REGISTRATIONS.remove();
            MAIL.remove();
        }
    }

    private static void configurePostgres(List<String> options) {
        String jdbc = System.getenv(POSTGRES_URL);
        String schema = "external_email_" + UUID.randomUUID().toString().replace("-", "");
        String separator = jdbc.contains("?") ? "&" : "?";
        options.addAll(List.of(
                "--spring.datasource.url=" + jdbc + separator + "currentSchema=" + schema,
                "--spring.datasource.username=" + System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                "--spring.datasource.password=" + System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"),
                "--spring.flyway.default-schema=" + schema,
                "--spring.flyway.clean-disabled=false"));
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    private static String downstreamAuthorization(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return "/oauth2/authorize?response_type=code&client_id=example-web&redirect_uri="
                + encode(DOWNSTREAM_CALLBACK) + "&scope=" + encode("openid example.read")
                + "&state=downstream-state&code_challenge_method=S256&code_challenge="
                + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private Map<String, String> begin(HttpClient browser, String id) throws Exception {
        var response = get(browser, "/oauth2/authorization/" + id);
        assertThat(response.statusCode()).isBetween(300, 399);
        var details = readForm(URI.create(location(response)).getRawQuery());
        assertThat(details).containsEntry("code_challenge_method", "S256");
        details.put("provider", id);
        return details;
    }

    private HttpResponse<String> complete(HttpClient browser, Map<String, String> details, boolean badNonce)
            throws Exception {
        String code = UUID.randomUUID().toString();
        provider.proofs.put(code, new Proof(details.get("code_challenge"), details.get("nonce"), badNonce));
        return get(
                browser,
                CALLBACK + details.get("provider") + "?code=" + code + "&state=" + encode(details.get("state")));
    }

    private Map<String, String> withCsrf(HttpClient browser, Map<String, String> input) throws Exception {
        var csrf = JSONObjectUtils.parse(get(browser, "/api/session/csrf").body());
        var result = new HashMap<>(input);
        result.put((String) csrf.get("parameterName"), (String) csrf.get("token"));
        return result;
    }

    private String confirmation(HttpClient browser) throws Exception {
        return (String) JSONObjectUtils.parse(get(browser, SIGNUP).body()).get("confirmationId");
    }

    private int accountCount() {
        return jdbc().queryForObject("select count(*) from jauth_local_account", Integer.class);
    }

    private JdbcTemplate jdbc() {
        return app.getBean(JdbcTemplate.class);
    }

    private HttpResponse<String> get(HttpClient browser, String path) throws Exception {
        return browser.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient browser, String path, Map<String, String> fields) throws Exception {
        return postForm(browser, path, form(fields));
    }

    private HttpResponse<String> postForm(HttpClient browser, String path, String body) throws Exception {
        return browser.send(
                request(path)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> exchange(HttpClient browser, String code, String verifier) throws Exception {
        String basic = Base64.getEncoder().encodeToString(("example-web:" + password).getBytes(StandardCharsets.UTF_8));
        var fields = Map.of(
                "grant_type",
                "authorization_code",
                "code",
                code,
                "code_verifier",
                verifier,
                "redirect_uri",
                DOWNSTREAM_CALLBACK);
        var exchange = request("/oauth2/token")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Authorization", "Basic " + basic)
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)))
                .build();
        return browser.send(exchange, HttpResponse.BodyHandlers.ofString());
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(field -> encode(field.getKey()) + "=" + encode(field.getValue()))
                .collect(Collectors.joining("&"));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + app.getWebServer().getPort() + path))
                .timeout(Duration.ofSeconds(10));
    }

    private static String location(HttpResponse<String> response) {
        return response.headers()
                .firstValue("Location")
                .orElseThrow(() -> new AssertionError("Expected a redirect, status was " + response.statusCode()));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Map<String, String> readForm(String input) {
        var fields = HashMap.<String, String>newHashMap(12);
        for (String part : input.split("&")) {
            String[] pair = part.split("=", 2);
            fields.put(
                    URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.length == 2 ? pair[1] : "", StandardCharsets.UTF_8));
        }
        return fields;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestRegistrations {
        @Bean
        @Primary
        ClientRegistrationRepository fixtureRegistrations() {
            return REGISTRATIONS.get();
        }

        @Bean
        MailSender fixtureMailSender() {
            var mailbox = MAIL.get();
            return new MailSender() {
                @Override
                public void send(SimpleMailMessage message) {
                    mailbox.latest().set(new SimpleMailMessage(message));
                    if (mailbox.failure().get()) {
                        throw new MailSendException("Fixture withholds delivery acknowledgement");
                    }
                }

                @Override
                public void send(SimpleMailMessage... messages) {
                    for (SimpleMailMessage message : messages) {
                        send(message);
                    }
                }
            };
        }
    }

    private record TestMailbox(AtomicReference<SimpleMailMessage> latest, AtomicBoolean failure) {
        TestMailbox() {
            this(new AtomicReference<>(), new AtomicBoolean());
        }
    }

    private record Proof(String challenge, String nonce, boolean badNonce) {}

    private static final class ProviderFixture implements AutoCloseable {
        private final Map<String, Proof> proofs = new ConcurrentHashMap<>();
        private final HttpServer server;
        private final String issuer;
        private final RSAKey key;

        private ProviderFixture() throws Exception {
            key = new RSAKeyGenerator(2048).keyID("fixture-signing").generate();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            issuer = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext(
                    "/jwks", exchange -> jsonResponse(exchange, 200, new JWKSet(key.toPublicJWK()).toString()));
            server.createContext(
                    "/github/user",
                    exchange -> jsonResponse(exchange, 200, "{\"id\":109873,\"login\":\"upstream-fixture\"}"));
            server.createContext("/github/token", exchange -> token(exchange, GITHUB));
            server.createContext("/google/token", exchange -> token(exchange, GOOGLE));
            server.start();
        }

        private ClientRegistration registration(String provider) {
            var builder = ClientRegistration.withRegistrationId(provider)
                    .clientId("fixture-" + provider)
                    .clientSecret(UUID.randomUUID().toString())
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .authorizationUri(issuer + "/" + provider + "/authorize")
                    .tokenUri(issuer + "/" + provider + "/token")
                    .clientName(provider);
            return GOOGLE.equals(provider)
                    ? builder.issuerUri(issuer)
                            .jwkSetUri(issuer + "/jwks")
                            .scope("openid", "email")
                            .build()
                    : builder.userInfoUri(issuer + "/github/user")
                            .userNameAttributeName("id")
                            .scope("read:user")
                            .build();
        }

        private void token(HttpExchange exchange, String name) throws IOException {
            try {
                var fields = readForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                var proof = proofs.remove(fields.get("code"));
                String challenge = Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256")
                                .digest(fields.get("code_verifier").getBytes(StandardCharsets.US_ASCII)));
                if (proof == null || !challenge.equals(proof.challenge())) {
                    jsonResponse(exchange, 400, "{\"error\":\"invalid_grant\"}");
                    return;
                }
                var response = HashMap.<String, Object>newHashMap(4);
                response.put("access_token", UUID.randomUUID().toString());
                response.put("token_type", "Bearer");
                response.put("expires_in", 90);
                if (GOOGLE.equals(name)) {
                    response.put("id_token", oidcToken(proof));
                    response.put("scope", "openid email");
                }
                jsonResponse(exchange, 200, JSONObjectUtils.toJSONString(response));
            } catch (Exception e) {
                jsonResponse(exchange, 500, "{\"error\":\"server_error\"}");
            }
        }

        private String oidcToken(Proof proof) throws Exception {
            Instant now = Instant.now();
            var claims = new JWTClaimsSet.Builder()
                    .issuer(issuer)
                    .subject("google-subject-fixture")
                    .audience(List.of("fixture-google"))
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(90)))
                    .claim("nonce", proof.badNonce() ? "different" : proof.nonce())
                    .claim("email", "verified@example.invalid")
                    .claim("email_verified", true)
                    .build();
            var token = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(key.getKeyID())
                            .build(),
                    claims);
            token.sign(new RSASSASigner(key));
            return token.serialize();
        }

        private static void jsonResponse(HttpExchange exchange, int code, String response) throws IOException {
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
