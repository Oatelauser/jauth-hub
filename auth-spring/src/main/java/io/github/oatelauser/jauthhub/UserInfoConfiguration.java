package io.github.oatelauser.jauthhub;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.oidc.web.OidcUserInfoEndpointFilter;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration(proxyBeanMethods = false)
class UserInfoConfiguration {

    @Bean
    @Order(0)
    SecurityFilterChain userInfoSecurity(
            HttpSecurity http,
            AuthorizationServerSettings settings,
            OAuth2AuthorizationService authorizations,
            PublicEndpointCors publicCors,
            JdbcTemplate jdbc,
            AccountGrants grants) {
        String endpoint = settings.getOidcUserInfoEndpoint();
        var provider = new OidcUserInfoAuthenticationProvider(authorizations);
        provider.setUserInfoMapper(context -> userInfo(context, jdbc, grants));
        var manager = new ProviderManager(provider);
        var userInfoEndpoint =
                new OidcUserInfoEndpointFilter(request -> authenticateUserInfo(manager, request), endpoint);

        // The authorization-server OIDC configurer selects JWT authentication in its default chain.
        http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(endpoint))
                .cors(cors -> cors.configurationSource(publicCors))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests.requestMatchers(HttpMethod.GET, endpoint)
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, endpoint)
                        .authenticated()
                        .anyRequest()
                        .denyAll())
                .oauth2ResourceServer(resourceServer -> resourceServer.opaqueToken(
                        opaque -> opaque.introspector(token -> authenticate(token, authorizations))))
                .addFilterAfter(userInfoEndpoint, AuthorizationFilter.class);
        return http.build();
    }

    private static OAuth2AuthenticatedPrincipal authenticate(String bearer, OAuth2AuthorizationService authorizations) {
        try {
            var authorization = authorizations.findByToken(bearer, OAuth2TokenType.ACCESS_TOKEN);
            if (authorization == null) {
                throw invalidToken();
            }
            var access = authorization.getAccessToken();
            if (access == null || !access.isActive()) {
                throw invalidToken();
            }
            var claims = access.getClaims();
            if (claims == null || !List.of(GrantCatalogPolicy.USER_INFO).equals(claims.get(JwtClaimNames.AUD))) {
                throw invalidToken();
            }
            return new DefaultOAuth2AuthenticatedPrincipal(authorization.getPrincipalName(), claims, List.of());
        } catch (DataAccessException exception) {
            throw new OAuth2IntrospectionException("UserInfo token validation unavailable", exception);
        }
    }

    private static OidcUserInfo userInfo(
            OidcUserInfoAuthenticationContext context, JdbcTemplate jdbc, AccountGrants grants) {
        var authorization = context.getAuthorization();
        String subject = authorization.getPrincipalName();
        var scopes = context.getAccessToken().getScopes();
        var account = jdbc
                .query(
                        "select username, verified_email from jauth_local_account where id = ? and enabled = true",
                        (row, number) -> new Account(row.getString("username"), row.getString("verified_email")),
                        subject)
                .stream()
                .findFirst()
                .orElseThrow(() -> new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_TOKEN));
        var claims = OidcUserInfo.builder().subject(subject);
        if (scopes.contains(OidcScopes.PROFILE)) {
            claims.preferredUsername(account.username());
        }
        if (scopes.contains(OidcScopes.EMAIL) && account.verifiedEmail() != null) {
            claims.email(account.verifiedEmail()).emailVerified(true);
        }
        grants.recordUse(authorization.getRegisteredClientId(), subject);
        return claims.build();
    }

    private static Authentication authenticateUserInfo(AuthenticationManager manager, Authentication request) {
        try {
            return manager.authenticate(request);
        } catch (DataAccessException exception) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR), exception);
        }
    }

    private static BadOpaqueTokenException invalidToken() {
        return new BadOpaqueTokenException("Invalid UserInfo access token");
    }

    private record Account(String username, String verifiedEmail) {}
}
