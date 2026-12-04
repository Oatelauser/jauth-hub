package io.github.oatelauser.jauthhub;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
class UpstreamProviderConfiguration {

    static final String GITHUB = "github";
    static final String GOOGLE = "google";
    static final String START_PATH = "/oauth2/authorization";
    static final String CALLBACK_PATH = "/login/oauth2/code";
    private static final String GITHUB_ISSUER = "https://github.com";
    private static final String GOOGLE_ISSUER = "https://accounts.google.com";
    private static final Pattern GITHUB_SUBJECT = Pattern.compile("[1-9][0-9]{0,19}");
    private static final Pattern OIDC_SUBJECT = Pattern.compile("[!-~]{1,255}");
    private static final Pattern GENERIC_ID = Pattern.compile("oidc-[a-z0-9](?:[a-z0-9-]{0,57}[a-z0-9])?");
    private static final String INVALID_IDENTITY = "Invalid upstream identity";

    @Bean
    UpstreamAccounts upstreamAccounts(
            JdbcTemplate jdbc,
            PasswordEncoder encoder,
            SignupPolicy signupPolicy,
            HostAccountAuthority hostAccounts,
            HostAccountPasswordProof hostPasswords,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy,
            UpstreamCatalog catalog) {
        boolean requiresVerifiedEmail = AccountFields.requiresVerifiedEmail(mailPolicy);
        return new UpstreamAccounts(
                jdbc,
                encoder,
                signupPolicy,
                hostAccounts,
                hostPasswords,
                requiresVerifiedEmail,
                catalog::trustVerifiedEmail);
    }

    @Bean
    UpstreamRuntimeRegistry upstreamClientRegistrations(
            AuthServerProperties properties, Environment environment, UpstreamProviderStore store) {
        Map<String, ClientRegistration> registrations = HashMap.newHashMap(2);
        addRegistration(registrations, GITHUB, "GITHUB", properties, environment);
        addRegistration(registrations, GOOGLE, "GOOGLE", properties, environment);
        return new UpstreamRuntimeRegistry(registrations, store, properties);
    }

    @Bean
    JwtDecoderFactory<ClientRegistration> upstreamIdTokenDecoderFactory(TrustedOidcDiscovery trusted) {
        return UpstreamHttpClients.idTokenDecoders(trusted);
    }

    @Bean
    @Order(2)
    SecurityFilterChain upstreamSecurity(
            HttpSecurity http,
            ClientRegistrationRepository registrations,
            UpstreamBrowserFlow flow,
            TrustedOidcDiscovery trusted)
            throws Exception {
        var matcher = PathPatternRequestMatcher.withDefaults();
        var context = new NullSecurityContextRepository();
        var requests = new UpstreamAuthorizationRequests(registrations, flow);
        http.securityMatcher(new OrRequestMatcher(
                matcher.matcher(HttpMethod.GET, START_PATH + "/{registrationId}"),
                matcher.matcher(HttpMethod.GET, CALLBACK_PATH + "/{registrationId}")));
        http.securityContext(security -> security.securityContextRepository(context));
        http.requestCache(AbstractHttpConfigurer::disable);
        http.headers(headers -> headers.referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER)));
        http.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(new Http403ForbiddenEntryPoint()));
        http.authorizeHttpRequests(requestsConfig -> requestsConfig.anyRequest().denyAll());
        http.oauth2Login(login -> login.loginPage(BrowserAuthorizationJourney.LOGIN_PATH)
                .clientRegistrationRepository(registrations)
                .authorizedClientRepository(new DiscardedUpstreamAuthorizedClients())
                .securityContextRepository(context)
                .authorizationEndpoint(endpoint ->
                        endpoint.authorizationRequestResolver(requests).authorizationRequestRepository(requests))
                .redirectionEndpoint(endpoint -> endpoint.baseUri(CALLBACK_PATH + "/*"))
                .tokenEndpoint(
                        endpoint -> endpoint.accessTokenResponseClient(UpstreamHttpClients.codeExchange(trusted)))
                .userInfoEndpoint(endpoint -> endpoint.userService(UpstreamHttpClients.githubIdentity())
                        .oidcUserService(UpstreamHttpClients.oidcIdentity(trusted)))
                .successHandler(flow::succeeded)
                .failureHandler(flow::failed));
        return http.build();
    }

    static UpstreamIdentity identity(Authentication authentication) {
        if (!(authentication instanceof OAuth2AuthenticationToken oauth) || !oauth.isAuthenticated()) {
            throw new IllegalArgumentException(INVALID_IDENTITY);
        }
        String id = oauth.getAuthorizedClientRegistrationId();
        if (GITHUB.equals(id)) {
            return githubIdentity(oauth);
        }
        if (GOOGLE.equals(id) || genericId(id)) {
            return oidcIdentity(oauth, id);
        }
        throw new IllegalArgumentException(INVALID_IDENTITY);
    }

    static boolean genericId(String id) {
        return id != null && GENERIC_ID.matcher(id).matches();
    }

    private static UpstreamIdentity githubIdentity(OAuth2AuthenticationToken oauth) {
        var principal = oauth.getPrincipal();
        if (principal == null) {
            throw new IllegalArgumentException(INVALID_IDENTITY);
        }
        Object id = principal.getAttribute("id");
        if (!(id instanceof Number number)
                || !GITHUB_SUBJECT.matcher(number.toString()).matches()) {
            throw new IllegalArgumentException(INVALID_IDENTITY);
        }
        return new UpstreamIdentity(GITHUB, GITHUB_ISSUER, number.toString(), null);
    }

    private static UpstreamIdentity oidcIdentity(OAuth2AuthenticationToken oauth, String id) {
        if (!(oauth.getPrincipal() instanceof OidcUser user)) {
            throw new IllegalArgumentException(INVALID_IDENTITY);
        }
        var token = user.getIdToken();
        var issuer = token.getIssuer();
        String subject = token.getSubject();
        if (issuer == null || subject == null || !OIDC_SUBJECT.matcher(subject).matches()) {
            throw new IllegalArgumentException(INVALID_IDENTITY);
        }
        String email = verifiedEmail(token.getClaims());
        var info = user.getUserInfo();
        if (email == null && genericId(id) && info != null && subject.equals(info.getSubject())) {
            email = verifiedEmail(info.getClaims());
        }
        return new UpstreamIdentity(id, issuer.toExternalForm(), subject, email);
    }

    private static String verifiedEmail(Map<String, Object> claims) {
        Object verified = claims.get(StandardClaimNames.EMAIL_VERIFIED);
        Object email = claims.get(StandardClaimNames.EMAIL);
        return Boolean.TRUE.equals(verified) && email instanceof String value ? value : null;
    }

    private static void addRegistration(
            Map<String, ClientRegistration> registrations,
            String provider,
            String environmentName,
            AuthServerProperties properties,
            Environment environment) {
        String configPrefix = "JAUTH_" + environmentName + "_CLIENT_";
        String clientId = environment.getProperty(configPrefix + "ID");
        String secret = environment.getProperty(configPrefix + "SECRET");
        if (!StringUtils.hasText(clientId) && !StringUtils.hasText(secret)) {
            return;
        }
        if (!StringUtils.hasText(clientId) || !StringUtils.hasText(secret)) {
            throw new IllegalArgumentException(
                    configPrefix + "ID and " + configPrefix + "SECRET must be configured together");
        }
        var registration = ClientRegistration.withRegistrationId(provider)
                .clientId(clientId)
                .clientSecret(secret)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(properties.issuer() + CALLBACK_PATH + "/" + provider);
        ClientRegistration configured = GITHUB.equals(provider) ? github(registration) : google(registration);
        registrations.put(provider, configured);
    }

    private static ClientRegistration github(ClientRegistration.Builder registration) {
        return registration
                .clientName("GitHub")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationUri(GITHUB_ISSUER + "/login/oauth/authorize")
                .tokenUri(GITHUB_ISSUER + "/login/oauth/access_token")
                .userInfoUri("https://api.github.com/user")
                .userNameAttributeName("id")
                .scope("read:user")
                .build();
    }

    private static ClientRegistration google(ClientRegistration.Builder registration) {
        return registration
                .clientName("Google")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .issuerUri(GOOGLE_ISSUER)
                .authorizationUri(GOOGLE_ISSUER + "/o/oauth2/v2/auth")
                .tokenUri("https://oauth2.googleapis.com/token")
                .jwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
                .userNameAttributeName("sub")
                .scope("openid", "email")
                .build();
    }
}
