package io.github.oatelauser.embeddedexample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.util.JSONObjectUtils;
import io.github.oatelauser.jauthhub.EmbeddedAuthServer;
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
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Exercises the host and authorization listener through their independent HTTP entry points.
 *
 * @author JAuth Hub contributors
 */
class EmbeddedExampleIntegrationTest {

    private static final String WEB_CLIENT = "example-web";
    private static final String USERNAME = "embedded-test-user";
    private static final String PROFILE = "/workbench/me";
    private static final String DISCOVERY = "/.well-known/openid-configuration";
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String CALLBACK = "/login/oauth2/code/jauth";
    private static final String CSRF = "/api/session/csrf";
    private static final String LOGIN = "/api/session/login";
    private static final String REVOKE = "/api/account/authorizations/revoke";
    private static final String AUDIENCE_SCOPE = "example.read";
    private static final String AUTH_MARKER = "嵌入验收的认证页面";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    private Path directory;

    @Test
    void servesTheHostAndAuthorizationServerInOneJvmWithIndependentSessions() throws Exception {
        var origins = localOrigins();
        String password = UUID.randomUUID().toString();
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
                            "--example-embedded.resource-client-secret=" + UUID.randomUUID())) {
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
        assertThat(consentUri.getPath()).isEqualTo("/oauth/consent");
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
        return fields.entrySet().stream()
                        .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                        .collect(Collectors.joining("&"))
                + "&" + encode((String) csrf.get("parameterName")) + "=" + encode((String) csrf.get("token"));
    }

    private static HttpResponse<String> get(HttpClient browser, URI uri) throws Exception {
        return browser.send(HttpRequest.newBuilder(uri).timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient browser, URI uri, String form) throws Exception {
        var request = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        return browser.send(request, HttpResponse.BodyHandlers.ofString());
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

    private record Origins(URI host, URI auth) {}
}
