package io.github.oatelauser.starterexample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.nimbusds.jose.util.JSONObjectUtils;
import io.github.oatelauser.jauthhub.EmbeddedAuthServer;
import io.github.oatelauser.jauthhub.HostAccountPasswordVerifier;
import io.github.oatelauser.jauthhub.HostAccountStateSource;
import io.github.oatelauser.springplus.web.autoconfigure.ExceptionHandlingAutoConfiguration;
import io.github.oatelauser.springplus.web.autoconfigure.SpringPlusWebAutoConfiguration;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Exercises Starter discovery through an independent Boot host.
 *
 * @author JAuth Hub contributors
 */
class EmbeddedStarterIntegrationTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String DISCOVERY = "/.well-known/openid-configuration";
    private static final String HOST_PATH = "/starter-host";
    private static final String HOST_PAGE = "Independent Starter host";
    private static final String AUTH_PAGE = "Starter authorization page";
    private static final String HOST_ACCOUNT = "starter-host-member";
    private static final String MANUAL_BEAN = "manualEmbeddedAuthServer";
    private static final String STARTER_ENABLED = "--jauth.embedded.enabled=";
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final long HOST_REVISION = 1L;

    @TempDir
    private Path directory;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "false")
    void leavesTheAuthorizationServerOffUnlessEnabled(String enabled) {
        String[] options = enabled == null ? new String[0] : new String[] {STARTER_ENABLED + enabled};
        try (var host = starterHost().run(options)) {
            assertThat(host.getBeansOfType(EmbeddedAuthServer.class)).isEmpty();
        }
    }

    @Test
    void usesTheManualBeanWithoutRequiringStarterSettings() {
        var manual = mock(EmbeddedAuthServer.class);
        try (var host = starterHost()
                .initializers(context -> context.getBeanFactory().registerSingleton(MANUAL_BEAN, manual))
                .run(STARTER_ENABLED + "true")) {
            assertThat(host.getBeansOfType(EmbeddedAuthServer.class)).containsOnlyKeys(MANUAL_BEAN);
            assertThat(host.getBean(EmbeddedAuthServer.class)).isSameAs(manual);
        }
    }

    @Test
    void startsAnIsolatedListenerWithHostAdaptersAndStopsItWithTheHost() throws Exception {
        int authorizationPort = availablePort();
        URI issuer = origin(authorizationPort);
        Path frontend = createFrontend();
        try (var browser = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build()) {
            try (var host = starterHost()
                    .run(
                            STARTER_ENABLED + "true",
                            "--spring.main.lazy-initialization=true",
                            "--jauth.embedded.issuer=" + issuer,
                            "--jauth.embedded.port=" + authorizationPort,
                            "--jauth.embedded.data-dir=" + directory.resolve("auth"),
                            "--jauth.embedded.ui-directory=" + frontend,
                            "--jauth.embedded.settings[JAUTH_ACCOUNT_MAIL_POLICY]=no-mail",
                            "--jauth.embedded.settings[jauth.embedded.enabled]=true")) {
                // The listener must be live before any host bean asks for it.
                var discovery = get(browser, issuer.resolve(DISCOVERY));
                assertThat(discovery.statusCode()).isEqualTo(HttpStatus.OK.value());
                assertThat(JSONObjectUtils.parse(discovery.body())).containsEntry("issuer", issuer.toString());
                assertThat(get(browser, issuer.resolve("/login")).body()).contains(AUTH_PAGE);
                assertThat(get(browser, issuer.resolve("/assets/starter-fixture.js"))
                                .body())
                        .isEqualTo("export {}");

                var servlet = (ServletWebServerApplicationContext) host;
                URI hostOrigin = origin(servlet.getWebServer().getPort());
                assertThat(hostOrigin).isNotEqualTo(issuer);
                assertThat(get(browser, hostOrigin.resolve(HOST_PATH)).body()).isEqualTo(HOST_PAGE);
                assertThat(get(browser, hostOrigin.resolve(DISCOVERY)).statusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND.value());
                assertThat(host.getBeansOfType(JdbcTemplate.class)).isEmpty();

                assertThat(host.getBeansOfType(EmbeddedAuthServer.class)).hasSize(1);
                var authorizationServer = host.getBean(EmbeddedAuthServer.class);
                assertThat(authorizationServer.port()).isEqualTo(authorizationPort);
                var subject = authorizationServer.provisionHostPasswordAccount(
                        UUID.randomUUID(), HOST_ACCOUNT, "starter-member", null);
                assertThat(subject).isNotBlank();
            }
        }
        try (var afterClose = HttpClient.newHttpClient()) {
            assertThatThrownBy(() -> get(afterClose, issuer.resolve(DISCOVERY))).isInstanceOf(ConnectException.class);
        }
    }

    private Path createFrontend() throws IOException {
        Path frontend = Files.createDirectory(directory.resolve("frontend"));
        Files.writeString(frontend.resolve("index.html"), "<!doctype html><title>" + AUTH_PAGE + "</title>");
        Path assets = Files.createDirectory(frontend.resolve("assets"));
        Files.writeString(assets.resolve("starter-fixture.js"), "export {}");
        return frontend;
    }

    private static SpringApplicationBuilder starterHost() {
        return new SpringApplicationBuilder(StarterHost.class)
                .properties(
                        "spring.config.name=starter-host-fixture",
                        "server.port=0",
                        "server.address=" + LOOPBACK,
                        "jauth.issuer=https://unrelated.example");
    }

    private static int availablePort() throws IOException {
        try (var listener = new ServerSocket(0, 0, InetAddress.getByName(LOOPBACK))) {
            return listener.getLocalPort();
        }
    }

    private static URI origin(int port) {
        return URI.create("http://" + LOOPBACK + ":" + port);
    }

    private static HttpResponse<String> get(HttpClient browser, URI address) throws IOException, InterruptedException {
        var request =
                HttpRequest.newBuilder(address).timeout(HTTP_TIMEOUT).GET().build();
        return browser.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration(
            exclude = {
                DataSourceAutoConfiguration.class,
                SpringPlusWebAutoConfiguration.class,
                ExceptionHandlingAutoConfiguration.class
            })
    static class StarterHost {

        @Bean
        RouterFunction<ServerResponse> starterHostPage() {
            return RouterFunctions.route()
                    .GET(HOST_PATH, request -> ServerResponse.ok().body(HOST_PAGE))
                    .build();
        }

        @Bean
        SecurityFilterChain starterHostSecurity(HttpSecurity http) throws Exception {
            return http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                    .build();
        }

        @Bean
        HostAccountStateSource starterHostAccountState() {
            return hostAccountId -> HOST_ACCOUNT.equals(hostAccountId)
                    ? Optional.of(new HostAccountStateSource.State(true, HOST_REVISION))
                    : Optional.empty();
        }

        @Bean
        HostAccountPasswordVerifier starterHostPasswordVerifier() {
            return (hostAccountId, password) -> OptionalLong.empty();
        }
    }
}
