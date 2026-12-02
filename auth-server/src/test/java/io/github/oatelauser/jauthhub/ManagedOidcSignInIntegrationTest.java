package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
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
import io.github.oatelauser.jauthhub.ProviderConfigurationIntegrationTest.DiscoveryFixture;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

class ManagedOidcSignInIntegrationTest {

    private static final String PROVIDER = "oidc-office";
    private static final String DISPLAY_NAME = "Office OIDC test";
    private static final String CLIENT = "office-client";
    private static final String ACTOR = "administrator-fixture";
    private static final String USERNAME = "office-member";
    private static final String SUBJECT = "stable-office-user";
    private static final String EMAIL = "member@example.test";
    private static final String ISSUER = "http://localhost:5173";
    private static final String CALLBACK = "/login/oauth2/code/" + PROVIDER;
    private static final String PROVIDERS = "/api/session/providers";
    private static final String CONNECTIONS = "/api/account/upstream";
    private static final String SIGNUP = "/api/session/external-signup";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final int RSA_KEY_BITS = 2048;
    private static final int FORM_BYTE_LIMIT = 8192;
    private static final int ID_TOKEN_TTL_SECONDS = 120;

    @TempDir
    Path scratch;

    private ServletWebServerApplicationContext app;
    private DiscoveryFixture tls;
    private OfficeProvider upstream;
    private UpstreamProviderStore store;

    private void start(String mailPolicy) throws Exception {
        tls = new DiscoveryFixture(scratch);
        upstream = new OfficeProvider(tls);
        app = (ServletWebServerApplicationContext) SpringApplication.run(
                AuthServerApplication.class,
                "--server.port=0",
                "--jauth.issuer=" + ISSUER,
                "--jauth.data-dir="
                        + scratch.resolve("system-b")
                                .toAbsolutePath()
                                .toString()
                                .replace('\\', '/'),
                "--JAUTH_EXTERNAL_SIGNUP_ENABLED=true",
                "--JAUTH_ACCOUNT_MAIL_POLICY=" + mailPolicy,
                "--JAUTH_OIDC_ALLOWED_ISSUERS=" + tls.issuer(),
                "--JAUTH_OIDC_CA_FILE=" + tls.certificate(),
                "--spring.main.banner-mode=off");
        jdbc().update("""
                insert into jauth_local_account (id, username, enabled, is_admin) values (?, ?, true, true)
                """, ACTOR, ACTOR);
        store = app.getBean(UpstreamProviderStore.class);
    }

    @AfterEach
    void stop() {
        if (app != null) {
            app.close();
        }
        if (tls != null) {
            tls.close();
        }
    }

    @Test
    void checksSignedIssuerAndNonceThenCreatesAndReusesLocalIdentity() throws Exception {
        start("no-mail");
        try (var browser = browser()) {
            assertThat(get(browser, PROVIDERS).body()).doesNotContain(PROVIDER);
            createProvider(false);
            String providers = get(browser, PROVIDERS).body();
            assertThat(providers).contains(PROVIDER, DISPLAY_NAME);
            assertThat(providers.contains(upstream.credential)).isFalse();
            rejectProof(browser, TokenFault.WRONG_SIGNATURE);
            rejectProof(browser, TokenFault.WRONG_ISSUER);
            rejectProof(browser, TokenFault.WRONG_NONCE);

            upstream.fault.set(TokenFault.NONE);
            assertThat(location(get(browser, begin(browser)))).isEqualTo("/register/external");
            assertThat(jdbc().queryForObject("select count(*) from jauth_local_account", Integer.class))
                    .isEqualTo(1);
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            var signup = json(get(browser, SIGNUP), HttpStatus.OK);
            assertThat(signup).containsEntry("eligibility", "ready");
            var form = Map.of("username", USERNAME, "confirmationId", (String) signup.get("confirmationId"));
            assertThat(location(submit(browser, SIGNUP, form))).isEqualTo("/login?authenticated");
            assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(HttpStatus.OK.value());
        }
        String account = linkedAccount();
        try (var browser = browser()) {
            assertThat(location(get(browser, begin(browser)))).isEqualTo("/login?authenticated");
            assertThat(get(browser, CONNECTIONS).body()).contains(PROVIDER, "\"bound\":true");
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(HttpStatus.NOT_FOUND.value());
            assertThat(linkedAccount()).isEqualTo(account);
            Integer accounts = jdbc().queryForObject("select count(*) from jauth_local_account", Integer.class);
            assertThat(accounts).isEqualTo(2);
        }
        assertThat(upstream.tokenRequests).hasValue(5);
        assertThat(upstream.pkceVerified).hasValue(5);
        assertThat(upstream.jwksRequests.get()).isPositive();
    }

    @Test
    void reenabledProviderRejectsEarlierCallbackWithoutRequestingTokens() throws Exception {
        start("no-mail");
        var created = createProvider(false);
        try (var browser = browser()) {
            String stale = begin(browser);
            var disabled = store.setEnabled(ACTOR, PROVIDER, created.version(), false);
            assertThat(get(browser, PROVIDERS).body()).doesNotContain(PROVIDER);
            store.setEnabled(ACTOR, PROVIDER, disabled.version(), true);
            assertThat(get(browser, PROVIDERS).body()).contains(PROVIDER);

            assertThat(location(get(browser, stale))).contains("upstream=error");
            assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(HttpStatus.NOT_FOUND.value());
            assertThat(upstream.tokenRequests).hasValue(0);
            assertThat(upstream.jwksRequests).hasValue(0);

            assertThat(location(get(browser, begin(browser)))).isEqualTo("/register/external");
            assertThat(upstream.tokenRequests).hasValue(1);
            assertThat(upstream.pkceVerified).hasValue(1);
        }
    }

    @Test
    void onlyBooleanUserInfoAssertionVerifiesEmail() throws Exception {
        start("verified-email");
        createProvider(true);
        try (var browser = browser()) {
            upstream.emailVerification.set("true");
            assertThat(location(get(browser, begin(browser)))).isEqualTo("/register/external");
            assertThat(json(get(browser, SIGNUP), HttpStatus.OK))
                    .containsEntry("eligibility", "verified_email_required");

            upstream.emailVerification.set(Boolean.TRUE);
            assertThat(location(get(browser, begin(browser)))).isEqualTo("/register/external");
            var signup = json(get(browser, SIGNUP), HttpStatus.OK);
            assertThat(signup).containsEntry("eligibility", "ready");
            var form = Map.of("username", USERNAME, "confirmationId", (String) signup.get("confirmationId"));
            assertThat(location(submit(browser, SIGNUP, form))).isEqualTo("/login?authenticated");
            assertThat(jdbc().queryForObject(
                                    "select verified_email from jauth_local_account where username = ?",
                                    String.class,
                                    USERNAME))
                    .isEqualTo(EMAIL);
        }
        assertThat(upstream.userInfoRequests).hasValue(2);
    }

    private UpstreamProviderStore.Provider createProvider(boolean trustVerifiedEmail) {
        return store.create(
                ACTOR,
                new UpstreamProviderStore.CreateDraft(
                        PROVIDER,
                        UpstreamProviderStore.Kind.OIDC,
                        DISPLAY_NAME,
                        tls.issuer(),
                        CLIENT,
                        upstream.credential,
                        true,
                        trustVerifiedEmail));
    }

    private void rejectProof(HttpClient browser, TokenFault fault) throws Exception {
        upstream.fault.set(fault);
        assertThat(location(get(browser, begin(browser)))).contains("upstream=error");
        assertThat(get(browser, SIGNUP).statusCode()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(get(browser, CONNECTIONS).statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    }

    private String begin(HttpClient browser) throws Exception {
        var authorize = URI.create(location(get(browser, "/oauth2/authorization/" + PROVIDER)));
        assertThat(authorize.getScheme()).isEqualTo("https");
        assertThat(authorize.getHost()).isEqualTo("localhost");
        assertThat(authorize.getPath()).isEqualTo("/authorize");
        var parameters = fields(authorize.getRawQuery());
        assertThat(parameters)
                .containsEntry("code_challenge_method", "S256")
                .containsEntry("redirect_uri", ISSUER + CALLBACK)
                .containsKeys("nonce", "state");

        var providerRequest = tls.discoverer("").requestFactory().createRequest(authorize, HttpMethod.GET);
        try (var response = providerRequest.execute()) {
            assertThat(response.getStatusCode().value()).isEqualTo(HttpStatus.SEE_OTHER.value());
            var callback = Objects.requireNonNull(response.getHeaders().getLocation());
            assertThat(callback.getPath()).isEqualTo(CALLBACK);
            return CALLBACK + "?" + Objects.requireNonNull(callback.getRawQuery());
        }
    }

    private JdbcTemplate jdbc() {
        return app.getBean(JdbcTemplate.class);
    }

    private String linkedAccount() {
        return jdbc().queryForObject("""
                select local_account_id from jauth_upstream_identity
                where provider_id = ? and issuer = ? and subject = ?
                """, String.class, PROVIDER, tls.issuer(), SUBJECT);
    }

    private HttpResponse<String> submit(HttpClient client, String path, Map<String, String> parameters)
            throws Exception {
        var csrf = json(get(client, "/api/session/csrf"), HttpStatus.OK);
        var form = new HashMap<>(parameters);
        form.put((String) csrf.get("parameterName"), (String) csrf.get("token"));
        return client.send(
                request(path)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(form)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + app.getWebServer().getPort() + path))
                .timeout(REQUEST_TIMEOUT);
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager())
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
    }

    private static String location(HttpResponse<String> response) {
        return response.headers()
                .firstValue("Location")
                .orElseThrow(() -> new AssertionError("Expected a redirect; status was " + response.statusCode()));
    }

    private static Map<String, Object> json(HttpResponse<String> response, HttpStatus status) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status.value());
        return JSONObjectUtils.parse(response.body());
    }

    private static Map<String, String> fields(String encoded) {
        var parameters = HashMap.<String, String>newHashMap(8);
        if (encoded == null) {
            return parameters;
        }
        for (String field : encoded.split("&")) {
            int separator = field.indexOf('=');
            if (separator >= 0) {
                parameters.put(
                        URLDecoder.decode(field.substring(0, separator), StandardCharsets.UTF_8),
                        URLDecoder.decode(field.substring(separator + 1), StandardCharsets.UTF_8));
            }
        }
        return parameters;
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private enum TokenFault {
        /** A valid signature, issuer, and nonce. */
        NONE,
        /** A proof with a changed signature and otherwise valid claims. */
        WRONG_SIGNATURE,
        /** A correctly signed proof issued for a different issuer. */
        WRONG_ISSUER,
        /** A correctly signed proof unrelated to the original authorization nonce. */
        WRONG_NONCE
    }

    private record Grant(String challenge, String nonce, String scopes, TokenFault fault) {}

    private static final class OfficeProvider {
        private final String credential = UUID.randomUUID().toString();
        private final String accessToken = UUID.randomUUID().toString();
        private final Map<String, Grant> grants = new ConcurrentHashMap<>(4);
        private final AtomicReference<TokenFault> fault = new AtomicReference<>(TokenFault.NONE);
        private final AtomicReference<Object> emailVerification = new AtomicReference<>();
        private final AtomicInteger tokenRequests = new AtomicInteger();
        private final AtomicInteger pkceVerified = new AtomicInteger();
        private final AtomicInteger jwksRequests = new AtomicInteger();
        private final AtomicInteger userInfoRequests = new AtomicInteger();
        private final RSAKey keys;
        private final String issuer;

        private OfficeProvider(DiscoveryFixture server) throws JOSEException {
            this.issuer = server.issuer();
            keys = new RSAKeyGenerator(RSA_KEY_BITS)
                    .keyID("test-office-signing")
                    .generate();
            server.serve("/authorize", this::authorize);
            server.serve("/token", this::token);
            server.serve("/userinfo", this::userInfo);
            server.serve("/jwks", this::jwks);
        }

        private void authorize(HttpExchange exchange) throws IOException {
            try (exchange) {
                var request = fields(exchange.getRequestURI().getRawQuery());
                if (!validAuthorization(request)) {
                    sendJson(exchange, HttpStatus.BAD_REQUEST, Map.of("error", "invalid_request"));
                    return;
                }
                String code = UUID.randomUUID().toString();
                grants.put(
                        code,
                        new Grant(
                                request.get("code_challenge"),
                                request.get("nonce"),
                                request.get("scope"),
                                fault.get()));
                String callback = ISSUER + CALLBACK + "?" + form(Map.of("code", code, "state", request.get("state")));
                exchange.getResponseHeaders().set("Location", callback);
                exchange.sendResponseHeaders(HttpStatus.SEE_OTHER.value(), -1);
            }
        }

        private static boolean validAuthorization(Map<String, String> request) {
            return CLIENT.equals(request.get("client_id"))
                    && (ISSUER + CALLBACK).equals(request.get("redirect_uri"))
                    && "code".equals(request.get("response_type"))
                    && "S256".equals(request.get("code_challenge_method"))
                    && request.keySet().containsAll(Set.of("code_challenge", "nonce", "scope", "state"));
        }

        private void token(HttpExchange exchange) throws IOException {
            try (exchange) {
                tokenRequests.incrementAndGet();
                byte[] bytes = exchange.getRequestBody().readNBytes(FORM_BYTE_LIMIT);
                var request = fields(new String(bytes, StandardCharsets.UTF_8));
                String code = request.get("code");
                Grant grant = code == null ? null : grants.remove(code);
                if (grant == null || !validExchange(request, grant)) {
                    sendJson(exchange, HttpStatus.BAD_REQUEST, Map.of("error", "invalid_grant"));
                    return;
                }
                pkceVerified.incrementAndGet();
                sendJson(
                        exchange,
                        HttpStatus.OK,
                        Map.of(
                                "access_token",
                                accessToken,
                                "token_type",
                                "Bearer",
                                "expires_in",
                                ID_TOKEN_TTL_SECONDS,
                                "scope",
                                grant.scopes(),
                                "id_token",
                                signedIdToken(grant)));
            }
        }

        private boolean validExchange(Map<String, String> request, Grant grant) {
            return CLIENT.equals(request.get("client_id"))
                    && credential.equals(request.get("client_secret"))
                    && "authorization_code".equals(request.get("grant_type"))
                    && (ISSUER + CALLBACK).equals(request.get("redirect_uri"))
                    && grant.challenge().equals(challenge(request.get("code_verifier")));
        }

        private String signedIdToken(Grant grant) throws IOException {
            Instant now = Instant.now();
            String tokenIssuer = grant.fault() == TokenFault.WRONG_ISSUER ? issuer + "/other" : issuer;
            String nonce =
                    grant.fault() == TokenFault.WRONG_NONCE ? UUID.randomUUID().toString() : grant.nonce();
            var claims = new JWTClaimsSet.Builder()
                    .issuer(tokenIssuer)
                    .subject(SUBJECT)
                    .audience(CLIENT)
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(ID_TOKEN_TTL_SECONDS)))
                    .claim("nonce", nonce)
                    .build();
            var jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(keys.getKeyID())
                            .build(),
                    claims);
            try {
                jwt.sign(new RSASSASigner(keys));
                String proof = jwt.serialize();
                return grant.fault() == TokenFault.WRONG_SIGNATURE ? changedSignature(proof) : proof;
            } catch (JOSEException ex) {
                throw new IOException("Cannot sign the test assertion", ex);
            }
        }

        private static String changedSignature(String jwt) {
            int start = jwt.lastIndexOf('.') + 1;
            char replacement = jwt.charAt(start) == 'A' ? 'B' : 'A';
            return jwt.substring(0, start) + replacement + jwt.substring(start + 1);
        }

        private static String challenge(String verifier) {
            if (verifier == null) {
                return null;
            }
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
                return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 unavailable", ex);
            }
        }

        private void userInfo(HttpExchange exchange) throws IOException {
            try (exchange) {
                userInfoRequests.incrementAndGet();
                Object verification = emailVerification.get();
                var claims = verification == null
                        ? Map.of("sub", SUBJECT)
                        : Map.of("sub", SUBJECT, "email", EMAIL, "email_verified", verification);
                sendJson(exchange, HttpStatus.OK, claims);
            }
        }

        private void jwks(HttpExchange exchange) throws IOException {
            try (exchange) {
                jwksRequests.incrementAndGet();
                sendJson(exchange, HttpStatus.OK, new JWKSet(keys.toPublicJWK()).toJSONObject());
            }
        }

        private static void sendJson(HttpExchange exchange, HttpStatus status, Map<String, ?> fields)
                throws IOException {
            byte[] body = JSONObjectUtils.toJSONString(fields).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.value(), body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
