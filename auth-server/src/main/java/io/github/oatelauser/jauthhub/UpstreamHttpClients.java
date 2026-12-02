package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

final class UpstreamHttpClients extends SimpleClientHttpRequestFactory {

    private UpstreamHttpClients() {
        setConnectTimeout(Duration.ofSeconds(3));
        setReadTimeout(Duration.ofSeconds(5));
    }

    @Override
    protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
        super.prepareConnection(connection, method);
        // Keep protocol credentials bound to their configured endpoints.
        connection.setInstanceFollowRedirects(false);
    }

    static RestClientAuthorizationCodeTokenResponseClient codeExchange() {
        var errors = new OAuth2ErrorResponseErrorHandler();
        var rest = RestClient.builder()
                .requestFactory(new UpstreamHttpClients())
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(
                        HttpStatusCode::isError,
                        (request, response) -> errors.handleError(request.getURI(), request.getMethod(), response))
                .build();
        var exchange = new RestClientAuthorizationCodeTokenResponseClient();
        exchange.setRestClient(rest);
        return exchange;
    }

    static DefaultOAuth2UserService githubIdentity() {
        var userInfo = new RestTemplate(new UpstreamHttpClients());
        userInfo.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        var service = new DefaultOAuth2UserService();
        service.setRestOperations(userInfo);
        return service;
    }

    static OidcUserService googleIdentity() {
        var service = new OidcUserService();
        // Google places the subject and optional email in the signed ID token.
        service.setRetrieveUserInfo(request -> false);
        return service;
    }

    static JwtDecoderFactory<ClientRegistration> idTokenDecoders() {
        var decoders = new ConcurrentHashMap<ClientRegistration, JwtDecoder>(1);
        return registration -> decoders.computeIfAbsent(registration, UpstreamHttpClients::idTokenDecoder);
    }

    private static JwtDecoder idTokenDecoder(ClientRegistration registration) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(
                        registration.getProviderDetails().getJwkSetUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(new RestTemplate(new UpstreamHttpClients()))
                .build();
        // Keep the decoder's JSON type for email_verified. A string is not a verification assertion.
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(new OidcIdTokenValidator(registration)));
        return decoder;
    }
}
