package io.github.oatelauser.embeddedexample;

import io.github.oatelauser.jauthhub.EmbeddedAuthServer;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.support.BasicAuthenticationInterceptor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.SpringOpaqueTokenIntrospector;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

@Configuration(proxyBeanMethods = false)
class EmbeddedExampleConfiguration {

    static final String REGISTRATION = "jauth";
    static final String AUDIENCE = "example-api";
    static final String READ_SCOPE = "example.read";
    private static final String PROFILE_PATH = "/workbench/me";
    private static final int HASH_COST = 12;

    @Bean(destroyMethod = "close")
    EmbeddedAuthServer embeddedAuthServer(EmbeddedExampleProperties properties) {
        var encoder = new BCryptPasswordEncoder(HASH_COST);
        var settings = new HashMap<String, Object>(Map.of(
                "server.port", properties.authPort(),
                "jauth.issuer", properties.issuer(),
                "jauth.data-dir", properties.authDataDirectory(),
                "JAUTH_LOCAL_ACCOUNT_FILE", properties.accountFile(),
                "JAUTH_ACCOUNT_MAIL_POLICY", "no-mail",
                "JAUTH_WEB_CLIENT_SECRET_HASH", "{bcrypt}" + encoder.encode(properties.webClientSecret()),
                "JAUTH_RESOURCE_CLIENT_SECRET_HASH", "{bcrypt}" + encoder.encode(properties.resourceClientSecret()),
                "JAUTH_WEB_REDIRECT_URI", properties.redirectUri()));
        if (StringUtils.hasText(properties.authUiDirectory())) {
            settings.put("jauth.embedded.ui-directory", properties.authUiDirectory());
        }
        return EmbeddedAuthServer.start(settings);
    }

    @Bean
    ClientRegistrationRepository exampleRegistrations(EmbeddedExampleProperties properties) {
        String issuer = properties.issuer();
        var registration = ClientRegistration.withRegistrationId(REGISTRATION)
                .clientId("example-web")
                .clientSecret(properties.webClientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(properties.redirectUri())
                .scope(OidcScopes.OPENID, READ_SCOPE)
                .issuerUri(issuer)
                .authorizationUri(issuer + "/oauth2/authorize")
                .tokenUri(issuer + "/oauth2/token")
                .jwkSetUri(issuer + "/oauth2/jwks")
                .userNameAttributeName(IdTokenClaimNames.SUB)
                .clientName("JAuth Hub")
                .build();
        return new InMemoryClientRegistrationRepository(registration);
    }

    @Bean
    OAuth2AuthorizedClientRepository exampleAuthorizedClients() {
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    @Bean
    SecurityFilterChain exampleSecurity(
            HttpSecurity http, ClientRegistrationRepository registrations, OAuth2AuthorizedClientRepository clients) {
        var requests = new DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization");
        requests.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        http.requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authorization -> authorization
                        .requestMatchers("/", "/index.html")
                        .permitAll()
                        .requestMatchers(PROFILE_PATH)
                        .authenticated()
                        .anyRequest()
                        .denyAll())
                .exceptionHandling(exceptions -> exceptions
                        .defaultAuthenticationEntryPointFor(
                                new LoginUrlAuthenticationEntryPoint("/"),
                                PathPatternRequestMatcher.withDefaults().matcher(PROFILE_PATH))
                        .defaultAuthenticationEntryPointFor(
                                new HttpStatusEntryPoint(HttpStatus.FORBIDDEN), AnyRequestMatcher.INSTANCE))
                .oauth2Login(login -> login.loginPage("/")
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(requests))
                        .authorizedClientRepository(clients)
                        .defaultSuccessUrl(PROFILE_PATH, true)
                        .failureUrl("/?error"))
                .logout(logout -> logout.logoutSuccessUrl("/"));
        return http.build();
    }

    @Bean
    OpaqueTokenIntrospector exampleIntrospector(EmbeddedExampleProperties properties) {
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(Duration.ofSeconds(3));
        transport.setReadTimeout(Duration.ofSeconds(5));
        var client = new RestTemplate(transport);
        // OAuth client_secret_basic form-encodes each credential before applying HTTP Basic.
        String clientId = URLEncoder.encode(AUDIENCE, StandardCharsets.UTF_8);
        String clientSecret = URLEncoder.encode(properties.resourceClientSecret(), StandardCharsets.UTF_8);
        client.getInterceptors().add(new BasicAuthenticationInterceptor(clientId, clientSecret));
        return new SpringOpaqueTokenIntrospector(properties.issuer() + "/oauth2/introspect", client);
    }
}
