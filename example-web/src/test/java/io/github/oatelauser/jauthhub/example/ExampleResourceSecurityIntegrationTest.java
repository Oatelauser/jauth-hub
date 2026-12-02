package io.github.oatelauser.jauthhub.example;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

class ExampleResourceSecurityIntegrationTest {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    @Test
    void protectedApiKeepsBearerErrorsAndReportsUnavailableIntrospection() throws Exception {
        var introspection = new AtomicReference<>(Reply.INACTIVE);
        var authority = startAuthority(introspection);
        try (var application = new SpringApplicationBuilder(ExampleWebApplication.class)
                        .run(
                                "--server.port=0",
                                "--example.auth-issuer=http://127.0.0.1:"
                                        + authority.getAddress().getPort(),
                                "--example.api-client-secret=" + UUID.randomUUID(),
                                "--spring.security.oauth2.client.registration.jauth.client-secret="
                                        + UUID.randomUUID());
                var client = HttpClient.newHttpClient()) {
            int port = ((ServletWebServerApplicationContext) application)
                    .getWebServer()
                    .getPort();
            var request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + ExampleResourceController.PROFILE_PATH))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + UUID.randomUUID())
                    .build();
            var invalid = requestProfile(client, request, introspection, Reply.INACTIVE);
            assertThat(invalid.statusCode()).isEqualTo(401);
            assertThat(invalid.headers().firstValue("www-authenticate").orElseThrow())
                    .contains("invalid_token");
            assertThat(invalid.body()).isEmpty();

            var scopeDenied = requestProfile(client, request, introspection, Reply.WITHOUT_SCOPE);
            assertThat(scopeDenied.statusCode()).isEqualTo(403);
            assertThat(scopeDenied.headers().firstValue("www-authenticate").orElseThrow())
                    .contains("insufficient_scope");
            assertThat(scopeDenied.body()).isEmpty();

            assertUnavailable(requestProfile(client, request, introspection, Reply.UNAVAILABLE));
            assertUnavailable(requestProfile(client, request, introspection, Reply.DISCONNECTED));

            var restored = requestProfile(client, request, introspection, Reply.ACTIVE);
            assertThat(restored.statusCode()).isEqualTo(200);
            assertThat(restored.headers().firstValue("content-type").orElseThrow())
                    .startsWith("application/json");
            assertThat(restored.body()).isEqualTo("{\"subject\":\"demo-subject\"}");

            assertManualSignIn(client, port, "reauthorize", "应用授权已失效");
            assertManualSignIn(client, port, "renewal-unconfirmed", "上次续期结果未能确认");
        } finally {
            authority.stop(0);
        }
    }

    private static HttpServer startAuthority(AtomicReference<Reply> introspection) throws IOException {
        var authority = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String issuer = "http://127.0.0.1:" + authority.getAddress().getPort();
        authority.createContext(
                "/.well-known/openid-configuration", exchange -> reply(exchange, 200, """
                {"issuer":"%1$s","authorization_endpoint":"%1$s/oauth2/authorize",
                "token_endpoint":"%1$s/oauth2/token","jwks_uri":"%1$s/oauth2/jwks",
                "subject_types_supported":["public"],"response_types_supported":["code"],
                "id_token_signing_alg_values_supported":["RS256"]}
                """.formatted(issuer)));
        authority.createContext("/oauth2/introspect", exchange -> {
            var result = introspection.get();
            if (result == Reply.DISCONNECTED) {
                exchange.close();
                return;
            }
            reply(exchange, result.status, result.body);
        });
        authority.start();
        return authority;
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] content = body.getBytes(StandardCharsets.UTF_8);
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, content.length);
            exchange.getResponseBody().write(content);
        }
    }

    private static HttpResponse<String> requestProfile(
            HttpClient client, HttpRequest request, AtomicReference<Reply> introspection, Reply reply)
            throws IOException, InterruptedException {
        introspection.set(reply);
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.headers().firstValue("www-authenticate")).isEmpty();
        assertThat(response.headers().firstValue("cache-control").orElseThrow()).contains("no-store");
        assertThat(response.body()).isEmpty();
    }

    private static void assertManualSignIn(HttpClient client, int port, String status, String notice)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/?status=" + status))
                .timeout(REQUEST_TIMEOUT)
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("location")).isEmpty();
        assertThat(response.body()).contains(notice, "href=\"/oauth2/authorization/jauth\">重新授权</a>");
    }

    private enum Reply {
        /** A successful introspection can still reject a revoked grant. */
        INACTIVE(200, "{\"active\":false}"),
        /** The token is usable elsewhere but has no permission to view this profile. */
        WITHOUT_SCOPE(200, "{\"active\":true,\"aud\":[\"example-api\"],\"sub\":\"demo-subject\",\"scope\":\"openid\"}"),
        /** An issuer outage must not expose its response body. */
        UNAVAILABLE(503, "{\"internal\":\"must stay private\"}"),
        /** The issuer can fail before any headers arrive. */
        DISCONNECTED(0, ""),
        /** Recovery of the dependency permits the same active token to work again. */
        ACTIVE(200, "{\"active\":true,\"aud\":[\"example-api\"],\"sub\":\"demo-subject\",\"scope\":\"example.read\"}");

        private final int status;
        private final String body;

        Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
