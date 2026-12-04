package io.github.oatelauser.jauthhub;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
class AuthSecurityConfiguration {

    @Bean
    @Order(1)
    SecurityFilterChain protocolSecurity(
            HttpSecurity http,
            AuthServerProperties properties,
            WebProtocol webProtocol,
            OAuth2AuthorizationService authorizations,
            RegisteredClientRepository clients,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            BrowserAccountSessions browserAccounts,
            AuthorizationAccountGuard accountGuard,
            SecurityAudit audit,
            ProtocolRequestQuota quotas,
            PublicEndpointCors publicCors)
            throws Exception {
        http.oauth2AuthorizationServer(server -> {
            server.oidc(Customizer.withDefaults());
            http.securityMatcher(new OrRequestMatcher(
                    server.getEndpointsMatcher(),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.OPTIONS, "/oauth2/token")));
            server.authorizationEndpoint(endpoint -> endpoint.consentPage(
                            properties.issuer() + BrowserAuthorizationJourney.CONSENT_PATH)
                    .authenticationProviders(providers -> installConsentProvider(
                            providers, authorizations, clients, jdbc, transactionManager, accountGuard, audit)));
            webProtocol.configure(server);
        });
        http.exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
                (request, response, exception) -> BrowserAuthorizationJourney.requireLogin(request, response),
                BrowserAuthorizationJourney.matcher(HttpMethod.GET)));
        http.requestCache(AbstractHttpConfigurer::disable);
        http.cors(cors -> cors.configurationSource(publicCors));
        http.headers(headers -> headers.cacheControl(cache -> cache.disable())
                .addHeaderWriter(SigningKeyConfiguration::writeProtocolCache)
                .referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER)));
        http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated());
        http.csrf(csrf -> csrf.withObjectPostProcessor(new ObjectPostProcessor<CsrfFilter>() {
            @Override
            public <O extends CsrfFilter> O postProcess(O filter) {
                // The protocol configuration excludes machine endpoints. Consent is a browser form.
                filter.setRequireCsrfProtectionMatcher(BrowserAuthorizationJourney.matcher(HttpMethod.POST));
                return filter;
            }
        }));
        http.addFilterAfter(new BrowserAuthorizationFilter(properties), CsrfFilter.class);
        http.addFilterAfter(quotas.browserAndPeerFilter(), CsrfFilter.class);
        http.addFilterAfter(new BrowserSessionLifetimeFilter(browserAccounts), SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain applicationSecurity(
            HttpSecurity http, BrowserAccountSessions browserAccounts, MfaBrowserFlow mfa, ProtocolRequestQuota quotas)
            throws Exception {
        http.authorizeHttpRequests(requests -> {
            configureSessionEndpoints(requests);
            configurePortalEndpoints(requests);
        });
        configureBrowserSessionFilters(http, browserAccounts, mfa);
        http.addFilterAfter(quotas.browserAndPeerFilter(), CsrfFilter.class);
        return http.build();
    }

    private static void configureSessionEndpoints(
            AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry requests) {
        requests.dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers(
                        HttpMethod.GET,
                        "/actuator/health/liveness",
                        "/actuator/health/readiness",
                        "/api/session/csrf",
                        "/api/session/providers",
                        "/api/session/branding",
                        "/api/session/branding/logo",
                        "/api/session/mfa",
                        "/api/session/registration",
                        "/api/session/password-recovery",
                        "/api/session/external-signup")
                .permitAll()
                .requestMatchers(
                        HttpMethod.POST,
                        "/api/session/login",
                        "/api/session/registration",
                        "/api/session/registration/verify",
                        "/api/session/password-recovery",
                        "/api/session/password-recovery/complete",
                        "/api/session/mfa/verify",
                        "/api/session/mfa/setup",
                        "/api/session/mfa/enroll",
                        "/api/session/mfa/complete",
                        "/api/session/mfa/cancel",
                        "/api/session/external-signup",
                        "/api/session/external-signup/resend",
                        "/api/session/external-signup/verify",
                        "/api/session/external-signup/cancel")
                .permitAll()
                .requestMatchers(
                        HttpMethod.GET,
                        "/api/authorization/consent",
                        "/api/account/upstream",
                        "/api/account/mfa",
                        "/api/account/security",
                        "/api/account/deletion",
                        "/api/account/authorizations")
                .authenticated()
                .requestMatchers(
                        HttpMethod.POST,
                        "/api/account/upstream/{provider}/bind",
                        "/api/account/upstream/{provider}/unbind",
                        "/api/account/mfa/start",
                        "/api/account/password",
                        "/api/account/deletion",
                        "/api/account/authorizations/revoke",
                        "/api/account/sessions/revoke-all")
                .authenticated();
    }

    private static void configurePortalEndpoints(
            AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry requests) {
        requests.requestMatchers(HttpMethod.GET, "/api/developer/context", "/api/developer/apps")
                .authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/developer/apps/{id}")
                .authenticated()
                .requestMatchers(
                        HttpMethod.POST,
                        "/api/developer/apps",
                        "/api/developer/apps/{id}/rotate",
                        "/api/developer/apps/{id}/replace-secret",
                        "/api/developer/apps/{id}/disable",
                        "/api/developer/apps/{id}/enable")
                .authenticated()
                .requestMatchers(
                        HttpMethod.GET,
                        "/api/admin/developers",
                        "/api/admin/catalog",
                        "/api/admin/providers",
                        "/api/admin/signup-policy")
                .hasRole("ADMIN")
                .requestMatchers(
                        HttpMethod.GET,
                        "/api/admin/accounts",
                        "/api/admin/accounts/{id}",
                        "/api/admin/accounts/recovery-target",
                        "/api/admin/audit")
                .hasRole("ADMIN")
                .requestMatchers(
                        HttpMethod.POST,
                        "/api/admin/catalog/resources",
                        "/api/admin/catalog/scopes",
                        "/api/admin/accounts/{id}/password-recovery",
                        "/api/admin/accounts/{id}/mfa-reset",
                        "/api/admin/accounts/{id}/enable",
                        "/api/admin/accounts/{id}/disable",
                        "/api/admin/accounts/{id}/deletion/begin",
                        "/api/admin/accounts/{id}/deletion/complete",
                        "/api/admin/accounts/{id}/apps/{application}/transfer",
                        "/api/admin/accounts/{id}/apps/{application}/dispose",
                        "/api/admin/providers")
                .hasRole("ADMIN")
                .requestMatchers(
                        HttpMethod.PUT,
                        "/api/admin/developers/{id}",
                        "/api/admin/catalog/scopes/enabled",
                        "/api/admin/signup-policy",
                        "/api/admin/providers/{id}",
                        "/api/admin/providers/{id}/enabled")
                .hasRole("ADMIN")
                .anyRequest()
                .denyAll();
    }

    private static void configureBrowserSessionFilters(
            HttpSecurity http, BrowserAccountSessions browserAccounts, MfaBrowserFlow mfa) throws Exception {
        http.requestCache(AbstractHttpConfigurer::disable);
        http.addFilterAfter(new BrowserSessionLifetimeFilter(browserAccounts), SecurityContextHolderFilter.class);
        http.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((request, response, exception) -> {
            var consent =
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/authorization/consent");
            String path = request.getServletPath();
            boolean accountRoute = path.startsWith("/api/account/")
                    || path.startsWith("/api/developer/")
                    || path.startsWith("/api/admin/");
            HttpStatus status =
                    consent.matches(request) || accountRoute ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN;
            new HttpStatusEntryPoint(status).commence(request, response, exception);
        }));
        http.headers(headers -> headers.referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER)));
        http.formLogin(form -> form.loginPage(BrowserAuthorizationJourney.LOGIN_PATH)
                .loginProcessingUrl("/api/session/login")
                // Primary password proof is scoped to MFA until the application explicitly saves a full context.
                .securityContextRepository(new NullSecurityContextRepository())
                .successHandler((request, response, authentication) -> mfa.passwordSucceeded(
                        request, response, authentication, "true".equals(request.getParameter("remember"))))
                .failureHandler((request, response, exception) ->
                        BrowserAuthorizationJourney.redirect(response, BrowserAuthorizationJourney.Page.ERROR)));
        http.logout(logout -> logout.logoutUrl("/api/session/logout")
                .logoutSuccessHandler((request, response, authentication) -> {
                    response.setStatus(HttpServletResponse.SC_SEE_OTHER);
                    response.setHeader(HttpHeaders.LOCATION, "/login");
                }));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    AuthenticationProvider localAccountAuthenticationProvider(
            LocalAccountServiceImpl accounts, PasswordEncoder encoder, HostAccountPasswordProof hostPasswords) {
        return new LocalAccountAuthenticationProvider(accounts, encoder, hostPasswords);
    }

    private static void installConsentProvider(
            List<AuthenticationProvider> providers,
            OAuth2AuthorizationService authorizations,
            RegisteredClientRepository clients,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            AuthorizationAccountGuard accountGuard,
            SecurityAudit audit) {
        providers.replaceAll(provider -> {
            if (provider instanceof OAuth2AuthorizationConsentAuthenticationProvider) {
                return new BrowserConsentProvider(
                        provider, authorizations, clients, jdbc, transactionManager, accountGuard, audit);
            }
            if (provider instanceof OAuth2AuthorizationCodeRequestAuthenticationProvider codeRequest) {
                codeRequest.setAuthenticationValidator(AuthSecurityConfiguration::validateAuthorizationRequest);
                return accountGuard.protectAuthorizationRequest(provider);
            }
            return provider;
        });
    }

    private static void validateAuthorizationRequest(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        String redirectUri = request.getRedirectUri();
        // Validate the literal URI registered for a Web app, including the loopback port.
        if (redirectUri == null
                || !context.getRegisteredClient().getRedirectUris().contains(redirectUri)) {
            throw new OAuth2AuthorizationCodeRequestAuthenticationException(
                    new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST), null);
        }
        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR.accept(context);
    }

    @Bean
    AuthorizationServerSettings authorizationServerSettings(AuthServerProperties properties) {
        return AuthorizationServerSettings.builder()
                .issuer(properties.issuer().toString())
                .build();
    }

    @Bean
    JwtDecoder tokenDecoder(JWKSource<SecurityContext> signingKeys) {
        return OAuth2AuthorizationServerConfiguration.jwtDecoder(signingKeys);
    }

    @Bean
    CookieSerializer cookieSerializer(AuthServerProperties properties) {
        DefaultCookieSerializer serializer = new BrowserCookieSerializer();
        serializer.setCookieName(properties.usesHttps() ? "__Host-jauth-session" : "jauth-session");
        serializer.setCookiePath("/");
        serializer.setUseSecureCookie(properties.usesHttps());
        serializer.setUseHttpOnlyCookie(true);
        serializer.setSameSite("Lax");
        return serializer;
    }

    private static final class BrowserCookieSerializer extends DefaultCookieSerializer {
        @Override
        public void writeCookieValue(CookieValue cookie) {
            Object duration = cookie.getRequest().getAttribute(BrowserAccountSessions.PERSIST_COOKIE_FOR);
            if (cookie.getCookieMaxAge() < 0 && duration instanceof Integer seconds) {
                cookie.setCookieMaxAge(seconds);
            }
            super.writeCookieValue(cookie);
        }
    }
}
