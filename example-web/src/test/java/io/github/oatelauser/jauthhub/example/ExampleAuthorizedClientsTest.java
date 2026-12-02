package io.github.oatelauser.jauthhub.example;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.HttpSessionEvent;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.util.HttpSessionMutexListener;

class ExampleAuthorizedClientsTest {

    private static final String REGISTRATION_ID = "jauth";
    private static final String SUBJECT = "example-user";
    private static final int WAIT_SECONDS = 10;
    private static final int WORKER_COUNT = 2;
    private static final long EXPIRED_SECONDS = 30;
    private static final String SUBJECT_CLAIM = "sub";
    private static final Set<String> SCOPES = Set.of("openid", "example.read");

    private final String access = UUID.randomUUID().toString();
    private final String successor = UUID.randomUUID().toString();
    private final String previousRefresh = UUID.randomUUID().toString();
    private final String nextRefresh = UUID.randomUUID().toString();
    private final String clientCredential = UUID.randomUUID().toString();
    private final AtomicInteger exchanges = new AtomicInteger();
    private final AtomicReference<String> lastForm = new AtomicReference<>();
    private final HttpSessionOAuth2AuthorizedClientRepository repository =
            new HttpSessionOAuth2AuthorizedClientRepository();
    private final MockHttpSession session = new MockHttpSession();
    private final OAuth2AuthenticationToken authentication = new OAuth2AuthenticationToken(
            new DefaultOAuth2User(Set.of(), Map.of(SUBJECT_CLAIM, SUBJECT), SUBJECT_CLAIM), Set.of(), REGISTRATION_ID);
    private final ExampleAuthorizedClients clients =
            new ExampleAuthorizedClients(repository, new ExampleSecurityConfiguration().refreshTokens());
    private HttpServer server;

    @AfterEach
    void cleanup() {
        if (server != null) {
            server.stop(0);
        }
        SecurityContextHolder.clearContext();
    }

    @Test
    void concurrentDashboardRequestsOnlyExchangeOnceAndKeepSuccessorInSession() throws Exception {
        start((exchange) -> reply(exchange, nextRefresh));
        seedExpiredClient();
        var ready = new CyclicBarrier(WORKER_COUNT);
        try (var workers = new ThreadPoolExecutor(
                WORKER_COUNT,
                WORKER_COUNT,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(WORKER_COUNT),
                Thread.ofPlatform().name("bff-test-", 0).factory())) {
            var first = workers.submit(() -> accessWhenReady(ready));
            var second = workers.submit(() -> accessWhenReady(ready));
            assertThat(first.get(WAIT_SECONDS, TimeUnit.SECONDS))
                    .isNotNull()
                    .isSameAs(second.get(WAIT_SECONDS, TimeUnit.SECONDS));
        }
        var stored =
                repository.<OAuth2AuthorizedClient>loadAuthorizedClient(REGISTRATION_ID, authentication, request());
        assertThat(stored).isNotNull();
        assertThat(stored.getAccessToken().getTokenValue()).isEqualTo(successor);
        assertThat(stored.getRefreshToken().getTokenValue()).isEqualTo(nextRefresh);
        assertThat(lastForm.get()).contains("grant_type=refresh_token", "refresh_token=" + previousRefresh);
        assertThat(exchanges.get()).isEqualTo(1);
        assertRotatedTokenStaysOnServer();
    }

    @Test
    void lostResponseClearsSessionAndReturnsCleanSignInWithoutRetry() throws Exception {
        start(HttpExchange::close);
        seedExpiredClient();
        var controller = new ExampleSiteController(clients, URI.create("http://localhost"));
        var model = new ExtendedModelMap();
        var request = request();
        var response = new MockHttpServletResponse();
        assertThat(controller.dashboard(authentication, null, request, response, model))
                .isEqualTo("redirect:/?status=renewal-unconfirmed");
        assertThat(model).isEmpty();
        assertThat(response.getContentAsString()).isEmpty();
        assertThat(response.getHeaderNames()).isEmpty();
        assertThat(session.isInvalid()).isTrue();
        assertThat(clients.access(authentication, request, response).status())
                .isEqualTo(ExampleAuthorizedClients.Status.REAUTHORIZE);
        assertThat(exchanges.get()).isEqualTo(1);
    }

    @Test
    void rejectedRefreshRequiresExplicitReauthorization() throws Exception {
        start(exchange -> {
            byte[] error = "{\"error\":\"invalid_grant\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(400, error.length);
            exchange.getResponseBody().write(error);
        });
        seedExpiredClient();
        var controller = new ExampleSiteController(clients, URI.create("http://localhost"));
        var request = request();
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        assertThat(controller.dashboard(authentication, null, request, response, model))
                .isEqualTo("redirect:/?status=reauthorize");
        assertThat(model).isEmpty();
        assertThat(session.isInvalid()).isTrue();
        assertThat(exchanges.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"401,REAUTHORIZE", "403,MISSING_SCOPE", "503,UNAVAILABLE"})
    void protectedProfileFailureIsDistinctAndNeverExposesAccount(int status, String result) throws Exception {
        start(exchange -> reply(exchange, nextRefresh));
        seedExpiredClient();
        server.createContext(ExampleResourceController.PROFILE_PATH, exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(status, -1);
            }
        });
        var controller = new ExampleSiteController(
                clients, URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
        var model = new ExtendedModelMap();
        var response = new MockHttpServletResponse();
        assertThat(controller.dashboard(authentication, oidcUser(), request(), response, model))
                .isEqualTo("dashboard");
        assertThat(model).containsOnlyKeys("profileStatus").containsEntry("profileStatus", result);
        assertThat(session.isInvalid()).isFalse();
        assertThat(exchanges.get()).isEqualTo(1);
    }

    @Test
    void refreshResponseWithoutRotatedTokenClearsSession() throws Exception {
        start((exchange) -> reply(exchange, null));
        seedExpiredClient();
        assertThat(clients.access(authentication, request(), new MockHttpServletResponse())
                        .status())
                .isEqualTo(ExampleAuthorizedClients.Status.RENEWAL_UNCONFIRMED);
        assertThat(session.isInvalid()).isTrue();
        assertThat(exchanges.get()).isEqualTo(1);
    }

    @Test
    void concurrentLogoutDoesNotRecreateSessionAfterRefresh() throws Exception {
        start(exchange -> {
            session.invalidate();
            reply(exchange, nextRefresh);
        });
        seedExpiredClient();
        var request = request();
        assertThat(clients.access(authentication, request, new MockHttpServletResponse())
                        .status())
                .isEqualTo(ExampleAuthorizedClients.Status.REAUTHORIZE);
        assertThat(session.isInvalid()).isTrue();
        assertThat(request.getSession(false)).isNull();
        assertThat(exchanges.get()).isEqualTo(1);
    }

    private OAuth2AuthorizedClient accessWhenReady(CyclicBarrier ready) throws Exception {
        var request = request();
        ready.await(WAIT_SECONDS, TimeUnit.SECONDS);
        return clients.access(authentication, request, new MockHttpServletResponse())
                .client();
    }

    private void seedExpiredClient() {
        new HttpSessionMutexListener().sessionCreated(new HttpSessionEvent(session));
        var registration = ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId("example-web")
                .clientSecret(clientCredential)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .scope(SCOPES)
                .redirectUri("http://localhost:8081/login/oauth2/code/jauth")
                .authorizationUri("http://localhost/oauth2/authorize")
                .tokenUri("http://127.0.0.1:" + server.getAddress().getPort() + "/oauth2/token")
                .build();
        Instant expiry = Instant.now().minusSeconds(EXPIRED_SECONDS);
        var expired = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, access, expiry.minusSeconds(EXPIRED_SECONDS), expiry, SCOPES);
        var refreshToken = new OAuth2RefreshToken(previousRefresh, expired.getIssuedAt());
        repository.saveAuthorizedClient(
                new OAuth2AuthorizedClient(registration, SUBJECT, expired, refreshToken),
                authentication,
                request(),
                new MockHttpServletResponse());
    }

    private MockHttpServletRequest request() {
        var request = new MockHttpServletRequest();
        request.setSession(session);
        return request;
    }

    private void assertRotatedTokenStaysOnServer() {
        var bearer = new AtomicReference<String>();
        server.createContext(ExampleResourceController.PROFILE_PATH, exchange -> {
            try (exchange) {
                bearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] profile = ("{\"subject\":\"" + SUBJECT + "\"}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, profile.length);
                exchange.getResponseBody().write(profile);
            }
        });
        var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var controller = new ExampleSiteController(clients, origin);
        var model = new ExtendedModelMap();
        var response = new MockHttpServletResponse();
        assertThat(controller.dashboard(authentication, oidcUser(), request(), response, model))
                .isEqualTo("dashboard");
        assertThat(bearer.get()).isEqualTo("Bearer " + successor);
        assertThat(model).containsOnlyKeys("profileStatus", "subject").containsEntry("profileStatus", "READY");
        assertThat(response.getHeaderNames()).doesNotContain("Authorization");
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    private static DefaultOidcUser oidcUser() {
        Instant now = Instant.now();
        var token = new OidcIdToken(
                UUID.randomUUID().toString(), now, now.plusSeconds(EXPIRED_SECONDS), Map.of(SUBJECT_CLAIM, SUBJECT));
        return new DefaultOidcUser(Set.of(), token);
    }

    private void start(com.sun.net.httpserver.HttpHandler result) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/oauth2/token", exchange -> {
            try (exchange) {
                exchanges.incrementAndGet();
                lastForm.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                result.handle(exchange);
            }
        });
        server.start();
    }

    private void reply(HttpExchange exchange, String refreshToken) throws IOException {
        String rotated = refreshToken == null ? "" : ",\"refresh_token\":\"" + refreshToken + "\"";
        byte[] response = ("{\"token_type\":\"Bearer\",\"expires_in\":600,\"access_token\":\"" + successor + "\""
                        + rotated + "}")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
    }
}
