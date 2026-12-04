package io.github.oatelauser.embeddedexample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.util.JSONObjectUtils;
import io.github.oatelauser.jauthhub.EmbeddedAuthServer;
import io.github.oatelauser.jauthhub.HostAccountPasswordVerifier;
import io.github.oatelauser.jauthhub.HostAccountStateSource;
import java.net.ConnectException;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.InetAddress;
import java.net.ServerSocket;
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
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Exercises the host and authorization listener through their independent HTTP entry points.
 *
 * @author JAuth Hub contributors
 */
class EmbeddedExampleIntegrationTest {

    private static final String WEB_CLIENT = "example-web";
    private static final String RESOURCE_CLIENT = "example-api";
    private static final String HOST_ACCOUNT = "workbench-member";
    private static final String OTHER_HOST_ACCOUNT = "another-workbench-member";
    private static final String USERNAME = "embedded-test-user";
    private static final String PROFILE = "/workbench/me";
    private static final String DISCOVERY = "/.well-known/openid-configuration";
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String CONSENT = "/oauth/consent";
    private static final String TOKEN = "/oauth2/token";
    private static final String INTROSPECT = "/oauth2/introspect";
    private static final String CALLBACK = "/login/oauth2/code/jauth";
    private static final String CSRF = "/api/session/csrf";
    private static final String LOGIN = "/api/session/login";
    private static final String SECURITY = "/api/account/security";
    private static final String PASSWORD_CHANGE = "/api/account/password";
    private static final String MFA_SETTINGS = "/api/account/mfa";
    private static final String MFA_INTERACTION = "/api/session/mfa";
    private static final String REGISTRATION = "/api/session/registration";
    private static final String REVOKE = "/api/account/authorizations/revoke";
    private static final String AUDIENCE_SCOPE = "example.read";
    private static final String ACCESS_TOKEN = "access_token";
    private static final String REFRESH_TOKEN = "refresh_token";
    private static final String AUTH_MARKER = "嵌入验收的认证页面";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final String webSecret = UUID.randomUUID().toString();
    private final String resourceSecret = UUID.randomUUID().toString();

    @TempDir
    private Path directory;

    @Test
    void servesTheHostAndAuthorizationServerInOneJvmWithIndependentSessions() throws Exception {
        var origins = localOrigins();
        String password = UUID.randomUUID().toString();
        String resourceSecretWithReservedCharacters = UUID.randomUUID() + "+/%=";
        Path account = createLocalAccount(password);
        Path ui = createUi();
        var cookies = new CookieManager();
        try (var browser = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(TIMEOUT)
                .build()) {
            try (var host = new SpringApplicationBuilder(EmbeddedExampleApplication.class)
                    .run(
                            "--server.port=" + origins.host().getPort(),
                            "--example-embedded.auth-port=" + origins.auth().getPort(),
                            "--example-embedded.issuer=" + origins.auth(),
                            "--example-embedded.redirect-uri=" + origins.host().resolve(CALLBACK),
                            "--example-embedded.auth-data-directory=" + directory.resolve("auth-state"),
                            "--example-embedded.auth-ui-directory=" + ui,
                            "--example-embedded.account-file=" + account,
                            "--example-embedded.web-client-secret=" + UUID.randomUUID(),
                            "--example-embedded.resource-client-secret=" + resourceSecretWithReservedCharacters)) {
                assertThat(host.getBean(EmbeddedAuthServer.class).port())
                        .isEqualTo(origins.auth().getPort());
                assertThat(host.getBeansOfType(JdbcTemplate.class)).isEmpty();
                var logging = LoggingSystem.get(getClass().getClassLoader());
                assertThat(logging.getLoggerConfiguration("org.apache.coyote.http11.Http11Processor")
                                .getConfiguredLevel())
                        .isEqualTo(LogLevel.WARN);

                verifyDispatch(browser, origins);
                login(browser, origins, password);

                var response = get(browser, origins.host().resolve(PROFILE));
                var identity = json(response);
                assertThat(identity).containsEntry("issuer", origins.auth().toString());
                assertThat(identity.get("subject")).isInstanceOf(String.class).isNotEqualTo(USERNAME);
                assertThat(cookies.getCookieStore().get(origins.host()))
                        .extracting(HttpCookie::getName)
                        .contains("JAUTH_EMBEDDED_HOST_SESSION")
                        .doesNotContain("jauth-session");
                assertThat(cookies.getCookieStore().get(origins.auth()))
                        .extracting(HttpCookie::getName)
                        .contains("jauth-session")
                        .doesNotContain("JAUTH_EMBEDDED_HOST_SESSION");

                var revocation = post(
                        browser,
                        origins.auth().resolve(REVOKE),
                        form(browser, origins.auth(), Map.of("id", WEB_CLIENT)));
                assertThat(location(revocation)).isEqualTo("/account/apps?revoked");
                assertThat(get(browser, origins.host().resolve(PROFILE)).statusCode())
                        .isEqualTo(401);
            }
        }
        try (var afterClose = HttpClient.newHttpClient()) {
            assertThatThrownBy(() -> get(afterClose, origins.auth().resolve(DISCOVERY)))
                    .isInstanceOf(ConnectException.class);
        }
    }

    @Test
    void revokesBoundCredentialsAcrossCommittedHostAccountTransitions() throws Exception {
        Origins origins = localOrigins();
        String password = UUID.randomUUID().toString();
        JdbcTemplate hostUsers = createHostUsers();
        try (var browser = HttpClient.newBuilder()
                        .cookieHandler(new CookieManager())
                        .connectTimeout(TIMEOUT)
                        .build();
                var server = startAccountServer(
                        origins,
                        hostUsers,
                        Map.of(
                                "JAUTH_LOCAL_ACCOUNT_FILE",
                                createLocalAccount(password).toString()))) {
            var protocol = new HostAccountProtocol(browser, origins);
            protocol.signIn(password);
            var unbound = protocol.issue();
            String subject = protocol.activeSubject(unbound.access());
            server.bindAccount(subject, HOST_ACCOUNT);
            protocol.assertRevoked(unbound);

            protocol.signIn(password);
            var beforeDisable = protocol.issue();
            assertThat(protocol.activeSubject(beforeDisable.access())).isEqualTo(subject);
            assertThat(protocol.activeSubject(beforeDisable.previousAccess())).isEqualTo(subject);
            server.bindAccount(subject, HOST_ACCOUNT);
            assertThat(protocol.activeSubject(beforeDisable.access())).isEqualTo(subject);
            assertUnavailableHostDeniesAccess(protocol, hostUsers, beforeDisable.access());
            assertThat(protocol.activeSubject(beforeDisable.access())).isEqualTo(subject);
            setHostEnabled(hostUsers, false);
            protocol.assertSession(false);
            protocol.assertRevoked(beforeDisable);
            protocol.submitPassword(password);
            protocol.assertSession(false);

            setHostEnabled(hostUsers, true);
            protocol.assertRevoked(beforeDisable);
            protocol.signIn(password);
            var beforeUnobservedChange = protocol.issue();
            assertThat(protocol.activeSubject(beforeUnobservedChange.access())).isEqualTo(subject);
            setHostEnabled(hostUsers, false);
            setHostEnabled(hostUsers, true);
            protocol.assertCodeRejected(beforeUnobservedChange);
            protocol.assertRevoked(beforeUnobservedChange);

            protocol.signIn(password);
            var beforeCredentialRevocation = protocol.issue();
            // Host credentials can be revoked without changing whether the account is enabled.
            setHostEnabled(hostUsers, true);
            protocol.assertRevoked(beforeCredentialRevocation);

            protocol.signIn(password);
            var beforeRemoval = protocol.issue();
            assertThat(protocol.activeSubject(beforeRemoval.access())).isEqualTo(subject);
            assertThat(hostUsers.update("delete from host_user where id = ?", HOST_ACCOUNT))
                    .isEqualTo(1);
            protocol.assertRefreshRejected(beforeRemoval);
            protocol.assertRevoked(beforeRemoval);
        }
    }

    @Test
    void provisionedHostUserCanSignInUntilHostDisablesAccess() throws Exception {
        Origins origins = localOrigins();
        String password = UUID.randomUUID().toString();
        String retryPassword = UUID.randomUUID().toString();
        UUID requestId = UUID.randomUUID();
        JdbcTemplate hostUsers = createHostUsers();
        try (var browser = HttpClient.newBuilder()
                        .cookieHandler(new CookieManager())
                        .connectTimeout(TIMEOUT)
                        .build();
                var server = startAccountServer(origins, hostUsers, Map.of())) {
            var protocol = new HostAccountProtocol(browser, origins);
            protocol.submitPassword(password);
            protocol.assertSession(false);

            assertThat(json(get(browser, origins.auth().resolve(REGISTRATION)))).containsEntry("enabled", false);
            String subject = provisionConcurrently(server, requestId, password);
            assertThat(server.provisionAccount(requestId, HOST_ACCOUNT, USERNAME, retryPassword, null))
                    .isEqualTo(subject);
            assertProvisioningConflicts(server, hostUsers, requestId, password);

            protocol.submitPassword(retryPassword);
            protocol.assertSession(false);
            protocol.signIn(password);
            var grants = protocol.issue();
            assertThat(protocol.activeSubject(grants.access())).isEqualTo(subject);

            setHostEnabled(hostUsers, false);
            protocol.assertRevoked(grants);
            protocol.submitPassword(password);
            protocol.assertSession(false);
        }
    }

    @Test
    void hostPasswordProofMustMatchTheCommittedHostRevision() throws Exception {
        Origins origins = localOrigins();
        String original = UUID.randomUUID().toString().repeat(3);
        String replacement = UUID.randomUUID().toString().repeat(3);
        UUID requestId = UUID.randomUUID();
        JdbcTemplate hostUsers = createHostUsers();
        var encoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
        replaceHostPassword(hostUsers, encoder, HOST_ACCOUNT, original);
        var rotateAfterProof = new AtomicReference<String>();
        HostAccountPasswordVerifier verifier = hostPasswordVerifier(hostUsers, encoder, rotateAfterProof);

        String subject;
        try (var browser = newBrowser();
                var visitor = newBrowser();
                var server = startAccountServer(origins, hostUsers, Map.of(), verifier)) {
            subject = server.provisionHostPasswordAccount(requestId, HOST_ACCOUNT, USERNAME, null);
            assertThat(server.provisionHostPasswordAccount(requestId, HOST_ACCOUNT, USERNAME, null))
                    .isEqualTo(subject);
            assertThatThrownBy(() -> server.provisionAccount(
                            requestId, HOST_ACCOUNT, USERNAME, UUID.randomUUID().toString(), null))
                    .isInstanceOf(IllegalStateException.class);

            var visitorProtocol = new HostAccountProtocol(visitor, origins);
            visitorProtocol.submitPassword(replacement);
            visitorProtocol.assertSession(false);

            var protocol = new HostAccountProtocol(browser, origins);
            protocol.signIn(original);
            var grants = protocol.issue();
            assertThat(protocol.activeSubject(grants.access())).isEqualTo(subject);
            assertHostPasswordCannotBeChangedLocally(browser, origins.auth(), original);
            assertMfaRequiresHostPassword(browser, origins.auth(), original, replacement);

            rotateAfterProof.set(replacement);
            visitorProtocol.submitPassword(original);
            visitorProtocol.assertSession(false);
            assertThat(rotateAfterProof.get()).isNull();
            protocol.assertRevoked(grants);
            assertThat(get(browser, origins.auth().resolve(MFA_INTERACTION)).statusCode())
                    .isEqualTo(404);

            visitorProtocol.submitPassword(original);
            visitorProtocol.assertSession(false);
            visitorProtocol.signIn(replacement);
            assertThat(visitorProtocol.activeSubject(visitorProtocol.issue().access()))
                    .isEqualTo(subject);
        }
        assertMissingHostVerifierDeniesPasswordLogin(origins, hostUsers, requestId, replacement);
        assertNoLocalPasswordHash(subject);
    }

    private static HttpClient newBrowser() {
        return HttpClient.newBuilder()
                .cookieHandler(new CookieManager())
                .connectTimeout(TIMEOUT)
                .build();
    }

    private static void assertHostPasswordCannotBeChangedLocally(HttpClient browser, URI issuer, String original)
            throws Exception {
        assertThat(json(get(browser, issuer.resolve(SECURITY))))
                .containsEntry("hasPassword", false)
                .containsEntry("hostManagedPassword", true);
        var attemptedChange = post(
                browser,
                issuer.resolve(PASSWORD_CHANGE),
                form(
                        browser,
                        issuer,
                        Map.of(
                                "currentPassword",
                                original,
                                "newPassword",
                                UUID.randomUUID().toString())));
        assertThat(attemptedChange.statusCode()).isEqualTo(409);
    }

    private static void assertMfaRequiresHostPassword(HttpClient browser, URI issuer, String correct, String wrong)
            throws Exception {
        assertThat(json(get(browser, issuer.resolve(MFA_SETTINGS))))
                .containsEntry("canConfirmWithPassword", true)
                .containsEntry("enrolled", false);
        URI start = issuer.resolve(MFA_SETTINGS + "/start");
        var rejected = post(browser, start, form(browser, issuer, Map.of("password", wrong)));
        assertThat(location(rejected)).isEqualTo("/account/connections?mfa=password");
        var accepted = post(browser, start, form(browser, issuer, Map.of("password", correct)));
        assertThat(location(accepted)).isEqualTo("/auth/mfa/setup");
        assertThat(json(get(browser, issuer.resolve(MFA_INTERACTION)))).containsEntry("stage", "setup");
    }

    private void assertMissingHostVerifierDeniesPasswordLogin(
            Origins origins, JdbcTemplate hostUsers, UUID requestId, String password) throws Exception {
        try (var browser = newBrowser();
                var server = startAccountServer(origins, hostUsers, Map.of())) {
            var protocol = new HostAccountProtocol(browser, origins);
            protocol.submitPassword(password);
            protocol.assertSession(false);
            assertThatThrownBy(() -> server.provisionHostPasswordAccount(requestId, HOST_ACCOUNT, USERNAME, null))
                    .isInstanceOf(IllegalStateException.class);
            String localPassword = UUID.randomUUID().toString();
            assertThatThrownBy(() -> server.provisionAccount(requestId, HOST_ACCOUNT, USERNAME, localPassword, null))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() ->
                            server.provisionAccount(UUID.randomUUID(), HOST_ACCOUNT, "other-user", localPassword, null))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    private void assertNoLocalPasswordHash(String subject) {
        var auth = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:file:" + directory.resolve("auth-state").resolve("jauth") + ";IFEXISTS=TRUE", "sa", ""));
        assertThat(auth.queryForObject(
                        "select password_hash from jauth_local_account where id = ?", String.class, subject))
                .isNull();
    }

    private static HostAccountPasswordVerifier hostPasswordVerifier(
            JdbcTemplate hostUsers, PasswordEncoder encoder, AtomicReference<String> rotateAfterProof) {
        return (hostId, password) -> {
            var match = hostUsers
                    .query(
                            """
                            select password_hash, security_revision from host_user
                            where id = ? and enabled = true and password_hash is not null
                            """,
                            (row, index) ->
                                    new HostPassword(row.getString("password_hash"), row.getLong("security_revision")),
                            hostId)
                    .stream()
                    .filter(stored -> encoder.matches(password, stored.hash()))
                    .findFirst();
            if (match.isEmpty()) {
                return OptionalLong.empty();
            }
            // Commit a password change after the proof was taken, before JAuth can use it.
            String replacement = rotateAfterProof.getAndSet(null);
            if (replacement != null) {
                replaceHostPassword(hostUsers, encoder, hostId, replacement);
            }
            return OptionalLong.of(match.get().revision());
        };
    }

    private static void replaceHostPassword(
            JdbcTemplate hostUsers, PasswordEncoder encoder, String hostId, String password) {
        assertThat(hostUsers.update("""
                        update host_user set password_hash = ?, security_revision = security_revision + 1 where id = ?
                        """, encoder.encode(password), hostId)).isEqualTo(1);
    }

    private static String provisionConcurrently(EmbeddedAuthServer server, UUID requestId, String password)
            throws Exception {
        var start = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<String> provision = () -> {
                start.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                return server.provisionAccount(requestId, HOST_ACCOUNT, USERNAME, password, null);
            };
            var first = threads.submit(provision);
            var second = threads.submit(provision);
            String subject = first.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertThat(second.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(subject);
            return subject;
        }
    }

    private static void assertProvisioningConflicts(
            EmbeddedAuthServer server, JdbcTemplate hostUsers, UUID requestId, String password) {
        UUID otherRequest = UUID.randomUUID();
        assertThatThrownBy(
                        () -> server.provisionAccount(otherRequest, OTHER_HOST_ACCOUNT, "other-user", password, null))
                .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
        hostUsers.update(
                "insert into host_user (id, enabled, security_revision) values (?, false, 0)", OTHER_HOST_ACCOUNT);
        assertThatThrownBy(
                        () -> server.provisionAccount(otherRequest, OTHER_HOST_ACCOUNT, "other-user", password, null))
                .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
        hostUsers.update("update host_user set enabled = true, security_revision = 1 where id = ?", OTHER_HOST_ACCOUNT);
        assertThatThrownBy(() -> server.provisionAccount(requestId, OTHER_HOST_ACCOUNT, USERNAME, password, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> server.provisionAccount(requestId, HOST_ACCOUNT, "other-user", password, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> server.provisionAccount(otherRequest, HOST_ACCOUNT, USERNAME, password, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> server.provisionAccount(otherRequest, OTHER_HOST_ACCOUNT, USERNAME, password, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(server.provisionAccount(otherRequest, OTHER_HOST_ACCOUNT, "other-user", password, null))
                .isNotBlank();
    }

    private static void assertUnavailableHostDeniesAccess(
            HostAccountProtocol protocol, JdbcTemplate hostUsers, String access) throws Exception {
        hostUsers.execute("alter table host_user rename to unavailable_host_user");
        try {
            assertThat(protocol.introspect(access)).containsEntry("active", false);
        } finally {
            hostUsers.execute("alter table unavailable_host_user rename to host_user");
        }
    }

    private JdbcTemplate createHostUsers() {
        var hostUsers = new JdbcTemplate(
                new DriverManagerDataSource("jdbc:h2:file:" + directory.resolve("workbench-users"), "sa", ""));
        hostUsers.execute("""
                create table host_user (
                    id varchar(100) primary key,
                    enabled boolean not null,
                    security_revision bigint not null,
                    password_hash varchar(255)
                )
                """);
        hostUsers.update("insert into host_user (id, enabled, security_revision) values (?, true, 0)", HOST_ACCOUNT);
        return hostUsers;
    }

    private static void setHostEnabled(JdbcTemplate hostUsers, boolean enabled) {
        assertThat(hostUsers.update("""
                        update host_user set enabled = ?, security_revision = security_revision + 1 where id = ?
                        """, enabled, HOST_ACCOUNT)).isEqualTo(1);
    }

    private EmbeddedAuthServer startAccountServer(
            Origins origins, JdbcTemplate hostUsers, Map<String, Object> accountSettings) {
        return startAccountServer(origins, hostUsers, accountSettings, null);
    }

    private EmbeddedAuthServer startAccountServer(
            Origins origins,
            JdbcTemplate hostUsers,
            Map<String, Object> accountSettings,
            HostAccountPasswordVerifier verifier) {
        HostAccountStateSource source = hostAccountId -> hostUsers
                .query(
                        """
                        select enabled, security_revision from host_user where id = ?
                        """,
                        (row, index) -> new HostAccountStateSource.State(
                                row.getBoolean("enabled"), row.getLong("security_revision")),
                        hostAccountId)
                .stream()
                .findFirst();
        var encoder = new BCryptPasswordEncoder(10);
        var settings = new HashMap<String, Object>(accountSettings);
        settings.put("server.port", origins.auth().getPort());
        settings.put("jauth.issuer", origins.auth().toString());
        settings.put("jauth.data-dir", directory.resolve("auth-state").toString());
        settings.put("JAUTH_ACCOUNT_MAIL_POLICY", "no-mail");
        settings.put("JAUTH_WEB_CLIENT_SECRET_HASH", "{bcrypt}" + encoder.encode(webSecret));
        settings.put("JAUTH_RESOURCE_CLIENT_SECRET_HASH", "{bcrypt}" + encoder.encode(resourceSecret));
        settings.put("JAUTH_WEB_REDIRECT_URI", origins.host().resolve(CALLBACK).toString());
        return EmbeddedAuthServer.start(settings, source, verifier);
    }

    private Path createLocalAccount(String password) throws Exception {
        Path fixture = directory.resolve("account.properties");
        return Files.writeString(
                fixture,
                "username=" + USERNAME + "\npasswordHash=" + new BCryptPasswordEncoder().encode(password) + "\n");
    }

    private Path createUi() throws Exception {
        Path ui = Files.createDirectory(directory.resolve("ui"));
        Path assets = Files.createDirectory(ui.resolve("assets"));
        Files.writeString(ui.resolve("index.html"), AUTH_MARKER);
        Files.writeString(assets.resolve("fixture.js"), "console.log('embedded');");
        return ui;
    }

    private static void verifyDispatch(HttpClient browser, Origins origins) throws Exception {
        assertThat(get(browser, origins.host()).body()).contains("嵌入版工作台").doesNotContain(AUTH_MARKER);
        assertThat(get(browser, origins.auth().resolve("/login")).body()).contains(AUTH_MARKER);
        assertThat(get(browser, origins.auth().resolve("/assets/fixture.js")).body())
                .contains("embedded");
        assertThat(json(get(browser, origins.auth().resolve(DISCOVERY))))
                .containsEntry("issuer", origins.auth().toString());
        assertThat(get(browser, origins.host().resolve(DISCOVERY)).statusCode()).isEqualTo(403);
        assertThat(get(browser, origins.host().resolve(CSRF)).statusCode()).isEqualTo(403);
        assertThat(get(browser, origins.auth().resolve(PROFILE)).statusCode()).isNotEqualTo(200);
        var anonymous = get(browser, origins.host().resolve(PROFILE));
        assertThat(origins.host().resolve(location(anonymous)).getPath()).isEqualTo("/");
    }

    private static void login(HttpClient browser, Origins origins, String password) throws Exception {
        var started = get(browser, origins.host().resolve("/oauth2/authorization/jauth"));
        URI authorization = URI.create(location(started));
        assertThat(authorization.toString())
                .startsWith(origins.auth().resolve(AUTHORIZE).toString());
        assertThat(query(authorization, "code_challenge_method")).isEqualTo("S256");
        assertThat(query(authorization, "redirect_uri"))
                .isEqualTo(origins.host().resolve(CALLBACK).toString());

        var login = get(browser, authorization);
        assertThat(origins.auth().resolve(location(login)).getPath()).isEqualTo("/login");
        var resumed = post(
                browser,
                origins.auth().resolve(LOGIN),
                form(browser, origins.auth(), Map.of("username", USERNAME, "password", password)));
        var consent = get(browser, origins.auth().resolve(location(resumed)));
        var consentUri = origins.auth().resolve(location(consent));
        assertThat(consentUri.getPath()).isEqualTo(CONSENT);
        String state = query(consentUri, "state");
        assertThat(json(get(browser, origins.auth().resolve("/api/authorization/consent?state=" + encode(state)))))
                .containsEntry("clientId", WEB_CLIENT);

        String fields = form(browser, origins.auth(), Map.of("client_id", WEB_CLIENT, "state", state));
        var approved =
                post(browser, origins.auth().resolve(AUTHORIZE), fields + "&scope=openid&scope=" + AUDIENCE_SCOPE);
        URI callback = URI.create(location(approved));
        assertThat(callback.toString())
                .startsWith(origins.host().resolve(CALLBACK).toString());
        assertThat(query(callback, "code")).isNotBlank();

        var signedIn = get(browser, callback);
        assertThat(origins.host().resolve(location(signedIn)).getPath()).isEqualTo(PROFILE);
    }

    private static Origins localOrigins() throws Exception {
        var loopback = InetAddress.getByName("127.0.0.1");
        try (var host = new ServerSocket(0, 1, loopback);
                var auth = new ServerSocket(0, 1, loopback)) {
            return new Origins(
                    URI.create("http://localhost:" + host.getLocalPort()),
                    URI.create("http://127.0.0.1:" + auth.getLocalPort()));
        }
    }

    private static String form(HttpClient browser, URI origin, Map<String, String> fields) throws Exception {
        var csrf = json(get(browser, origin.resolve(CSRF)));
        return encodeForm(fields) + "&" + encode((String) csrf.get("parameterName")) + "="
                + encode((String) csrf.get("token"));
    }

    private static String encodeForm(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static HttpResponse<String> get(HttpClient browser, URI uri) throws Exception {
        return browser.send(HttpRequest.newBuilder(uri).timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient browser, URI uri, String form) throws Exception {
        return browser.send(formRequest(uri, form).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder formRequest(URI uri, String form) {
        return HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form));
    }

    private static Map<String, Object> json(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        return JSONObjectUtils.parse(response.body());
    }

    private static String query(URI uri, String key) {
        String value =
                UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst(key);
        assertThat(value).isNotNull();
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String location(HttpResponse<String> response) {
        assertThat(response.statusCode()).isBetween(300, 399);
        return response.headers().firstValue("Location").orElseThrow();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private final class HostAccountProtocol {

        private final HttpClient browser;
        private final URI issuer;
        private final URI callback;

        private HostAccountProtocol(HttpClient browser, Origins origins) {
            this.browser = browser;
            issuer = origins.auth();
            callback = origins.host().resolve(CALLBACK);
        }

        private void signIn(String password) throws Exception {
            submitPassword(password);
            assertSession(true);
        }

        private void submitPassword(String password) throws Exception {
            var submitted = post(
                    browser,
                    issuer.resolve(LOGIN),
                    form(browser, issuer, Map.of("username", USERNAME, "password", password)));
            assertThat(submitted.statusCode()).isBetween(300, 399);
        }

        private void assertSession(boolean authenticated) throws Exception {
            assertThat(json(get(browser, issuer.resolve(CSRF)))).containsEntry("authenticated", authenticated);
        }

        private Grants issue() throws Exception {
            var first = json(exchange(approvedCode()));
            String refreshToken = (String) first.get(REFRESH_TOKEN);
            var rotated = json(refresh(refreshToken));
            assertThat(rotated.get(REFRESH_TOKEN)).isNotNull().isNotEqualTo(refreshToken);
            return new Grants(
                    (String) rotated.get(ACCESS_TOKEN),
                    (String) first.get(ACCESS_TOKEN),
                    (String) rotated.get(REFRESH_TOKEN),
                    approvedCode());
        }

        private PendingCode approvedCode() throws Exception {
            String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
            String challenge = Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(
                            MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8)));
            String queryString = encodeForm(Map.of(
                    "response_type",
                    "code",
                    "client_id",
                    WEB_CLIENT,
                    "redirect_uri",
                    callback.toString(),
                    "scope",
                    "openid " + AUDIENCE_SCOPE,
                    "state",
                    UUID.randomUUID().toString(),
                    "code_challenge",
                    challenge,
                    "code_challenge_method",
                    "S256"));
            URI redirect = issuer.resolve(location(get(browser, issuer.resolve(AUTHORIZE + "?" + queryString))));
            if (CONSENT.equals(redirect.getPath())) {
                String fields =
                        form(browser, issuer, Map.of("client_id", WEB_CLIENT, "state", query(redirect, "state")));
                redirect = issuer.resolve(location(
                        post(browser, issuer.resolve(AUTHORIZE), fields + "&scope=openid&scope=" + AUDIENCE_SCOPE)));
            }
            assertThat(redirect.toString()).startsWith(callback + "?");
            return new PendingCode(query(redirect, "code"), verifier);
        }

        private HttpResponse<String> exchange(PendingCode code) throws Exception {
            return tokenRequest(
                    TOKEN,
                    WEB_CLIENT,
                    webSecret,
                    Map.of(
                            "grant_type", "authorization_code",
                            "code", code.value(),
                            "code_verifier", code.verifier(),
                            "redirect_uri", callback.toString()));
        }

        private HttpResponse<String> refresh(String token) throws Exception {
            return tokenRequest(
                    TOKEN, WEB_CLIENT, webSecret, Map.of("grant_type", REFRESH_TOKEN, REFRESH_TOKEN, token));
        }

        private Map<String, Object> introspect(String token) throws Exception {
            return json(tokenRequest(INTROSPECT, RESOURCE_CLIENT, resourceSecret, Map.of("token", token)));
        }

        private String activeSubject(String token) throws Exception {
            var state = introspect(token);
            assertThat(state).containsEntry("active", true);
            String subject = (String) state.get("sub");
            assertThat(subject).isNotBlank().isNotEqualTo(USERNAME);
            return subject;
        }

        private void assertRevoked(Grants grants) throws Exception {
            assertThat(introspect(grants.access())).containsEntry("active", false);
            assertThat(introspect(grants.previousAccess())).containsEntry("active", false);
            assertCodeRejected(grants);
            assertRefreshRejected(grants);
            assertSession(false);
        }

        private void assertCodeRejected(Grants grants) throws Exception {
            assertInvalidGrant(exchange(grants.pending()));
        }

        private void assertRefreshRejected(Grants grants) throws Exception {
            assertInvalidGrant(refresh(grants.refresh()));
        }

        private HttpResponse<String> tokenRequest(
                String endpoint, String client, String secret, Map<String, String> parameters) throws Exception {
            String basic = Base64.getEncoder().encodeToString((client + ":" + secret).getBytes(StandardCharsets.UTF_8));
            var request = formRequest(issuer.resolve(endpoint), encodeForm(parameters))
                    .header("Authorization", "Basic " + basic)
                    .build();
            return browser.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static void assertInvalidGrant(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(JSONObjectUtils.parse(response.body())).containsEntry("error", "invalid_grant");
    }

    private record PendingCode(String value, String verifier) {}

    private record HostPassword(String hash, long revision) {}

    private record Grants(String access, String previousAccess, String refresh, PendingCode pending) {}

    private record Origins(URI host, URI auth) {}
}
