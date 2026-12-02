package io.github.oatelauser.jauthhub.example;

import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.support.BasicAuthenticationInterceptor;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.RefreshTokenOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.SpringOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.HttpSessionMutexListener;

@Configuration(proxyBeanMethods = false)
class ExampleSecurityConfiguration {

    private static final String RESOURCE_AUTHORITY = "SCOPE_example.read";
    private static final String REGISTRATION = "jauth";

    @Bean
    @Order(1)
    SecurityFilterChain resourceSecurity(HttpSecurity http, OpaqueTokenIntrospector introspector) throws Exception {
        http.securityMatcher("/resource/**");
        http.sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        http.requestCache(AbstractHttpConfigurer::disable);
        http.authorizeHttpRequests(requests -> requests.anyRequest().hasAuthority(RESOURCE_AUTHORITY));
        http.oauth2ResourceServer(resource -> resource.opaqueToken(opaque -> opaque.introspector(introspector))
                .withObjectPostProcessor(new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                    @Override
                    public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
                        var bearer =
                                new AuthenticationEntryPointFailureHandler(new BearerTokenAuthenticationEntryPoint());
                        filter.setAuthenticationFailureHandler((request, response, failure) -> {
                            // A failed introspection is an issuer dependency outage, so a bearer challenge would
                            // mislead.
                            if (failure instanceof AuthenticationServiceException
                                    && failure.getCause() instanceof OAuth2IntrospectionException) {
                                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                                return;
                            }
                            bearer.onAuthenticationFailure(request, response, failure);
                        });
                        return filter;
                    }
                }));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain browserSecurity(
            HttpSecurity http, ClientRegistrationRepository registrations, OAuth2AuthorizedClientRepository clients)
            throws Exception {
        var authorization = new DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization");
        authorization.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        var registration = registrations.findByRegistrationId(REGISTRATION);
        if (registration == null || !StringUtils.hasText(registration.getClientSecret())) {
            throw new IllegalStateException("EXAMPLE_WEB_CLIENT_SECRET is required");
        }
        http.authorizeHttpRequests(requests -> requests.requestMatchers("/", "/example.css", "/error")
                .permitAll()
                .anyRequest()
                .authenticated());
        http.exceptionHandling(errors -> errors.authenticationEntryPoint(new LoginUrlAuthenticationEntryPoint("/")));
        http.requestCache(AbstractHttpConfigurer::disable);
        http.oauth2Login(
                login -> login.authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(authorization))
                        .tokenEndpoint(token -> token.accessTokenResponseClient(codeExchange()))
                        .userInfoEndpoint(userInfo -> userInfo.oidcUserService(idTokenIdentity()))
                        .authorizedClientRepository(clients)
                        .successHandler(ExampleSessionLifetime.signInSucceeded())
                        .failureUrl("/?error"));
        http.addFilterBefore(new ExampleSessionLifetime(), AuthorizationFilter.class);
        http.logout(logout -> logout.logoutSuccessUrl("/"));
        http.headers(headers -> headers.contentSecurityPolicy(policy -> policy.policyDirectives(
                "default-src 'none'; style-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")));
        return http.build();
    }

    @Bean
    OAuth2AuthorizedClientRepository authorizedClients() {
        // End the example's authorized client along with its browser session.
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    @Bean
    ServletListenerRegistrationBean<HttpSessionMutexListener> authorizedClientSessionMutex() {
        return new ServletListenerRegistrationBean<>(new HttpSessionMutexListener());
    }

    @Bean
    RefreshTokenOAuth2AuthorizedClientProvider refreshTokens() {
        var exchange = new RestClientRefreshTokenTokenResponseClient();
        exchange.setRestClient(tokenEndpointClient());
        var provider = new RefreshTokenOAuth2AuthorizedClientProvider();
        provider.setAccessTokenResponseClient(exchange);
        provider.setClockSkew(ExampleAuthorizedClients.REFRESH_MARGIN);
        return provider;
    }

    private RestClientAuthorizationCodeTokenResponseClient codeExchange() {
        var exchange = new RestClientAuthorizationCodeTokenResponseClient();
        exchange.setRestClient(tokenEndpointClient());
        return exchange;
    }

    private RestClient tokenEndpointClient() {
        var errors = new OAuth2ErrorResponseErrorHandler();
        return RestClient.builder()
                .requestFactory(new ExampleHttpTransport())
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(
                        HttpStatusCode::isError,
                        (request, response) -> errors.handleError(request.getURI(), request.getMethod(), response))
                .build();
    }

    private OidcUserService idTokenIdentity() {
        var service = new OidcUserService();
        // The business access token is scoped to the example API. The validated ID Token supplies the subject.
        service.setRetrieveUserInfo(request -> false);
        return service;
    }

    @Bean
    OpaqueTokenIntrospector tokenIntrospector(
            @Value("${example.auth-issuer}") String issuer,
            @Value("${example.api-client-secret}") String secret,
            @Value("${example.api-audience}") String audience) {
        if (!StringUtils.hasText(secret)) {
            throw new IllegalStateException("EXAMPLE_API_CLIENT_SECRET is required");
        }
        var operations = new RestTemplate(new ExampleHttpTransport());
        operations.setInterceptors(List.of(new BasicAuthenticationInterceptor("example-api", secret)));
        var delegate = new SpringOpaqueTokenIntrospector(issuer + "/oauth2/introspect", operations);
        return new AudienceCheckingIntrospector(delegate, audience);
    }
}
