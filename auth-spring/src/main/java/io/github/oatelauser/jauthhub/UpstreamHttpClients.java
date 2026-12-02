package io.github.oatelauser.jauthhub;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

final class UpstreamHttpClients extends SimpleClientHttpRequestFactory {

    private static final int RESPONSE_LIMIT = 256 * 1024;
    private static final int BUFFER_SIZE = 4096;
    private static final Duration RESPONSE_DEADLINE = Duration.ofSeconds(10);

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

    static OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> codeExchange(
            TrustedOidcDiscovery trusted) {
        var standard = tokenClient(new UpstreamHttpClients());
        var generic = tokenClient(trusted.requestFactory());
        return request -> {
            Object savedVersion = request.getAuthorizationExchange()
                    .getAuthorizationRequest()
                    .getAttribute(UpstreamRuntimeRegistry.VERSION);
            long expected = savedVersion instanceof Long version ? version : 0;
            if (expected != UpstreamRuntimeRegistry.versionOf(request.getClientRegistration())) {
                throw new OAuth2AuthorizationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT));
            }
            return (isGeneric(request.getClientRegistration()) ? generic : standard).getTokenResponse(request);
        };
    }

    private static RestClientAuthorizationCodeTokenResponseClient tokenClient(ClientHttpRequestFactory factory) {
        var errors = new OAuth2ErrorResponseErrorHandler();
        var rest = RestClient.builder()
                .requestFactory(factory)
                .requestInterceptor(UpstreamHttpClients::boundedResponse)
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
        return userInfoClient(new UpstreamHttpClients());
    }

    private static DefaultOAuth2UserService userInfoClient(ClientHttpRequestFactory factory) {
        var userInfo = new RestTemplate(factory);
        userInfo.getInterceptors().add(UpstreamHttpClients::boundedResponse);
        userInfo.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        var service = new DefaultOAuth2UserService();
        service.setRestOperations(userInfo);
        return service;
    }

    static OAuth2UserService<OidcUserRequest, OidcUser> oidcIdentity(TrustedOidcDiscovery trusted) {
        var google = new OidcUserService();
        // Google places the subject and optional email in the signed ID token.
        google.setRetrieveUserInfo(request -> false);
        var generic = new OidcUserService();
        generic.setOauth2UserService(userInfoClient(trusted.requestFactory()));
        // A trusted issuer still has to assert email verification with a JSON boolean.
        generic.setClaimTypeConverterFactory(registration -> claims -> claims);
        return request -> (isGeneric(request.getClientRegistration()) ? generic : google).loadUser(request);
    }

    static JwtDecoderFactory<ClientRegistration> idTokenDecoders(TrustedOidcDiscovery trusted) {
        var decoders = new ConcurrentHashMap<String, DecoderEntry>(4);
        var standardFactory = new UpstreamHttpClients();
        return registration -> decoders.compute(registration.getRegistrationId(), (id, current) -> {
                    if (current != null && current.registration() == registration) {
                        return current;
                    }
                    var factory = isGeneric(registration) ? trusted.requestFactory() : standardFactory;
                    return new DecoderEntry(registration, idTokenDecoder(registration, factory));
                })
                .decoder();
    }

    private static JwtDecoder idTokenDecoder(ClientRegistration registration, ClientHttpRequestFactory factory) {
        var jwks = new RestTemplate(factory);
        jwks.getInterceptors().add(UpstreamHttpClients::boundedResponse);
        var decoder = NimbusJwtDecoder.withJwkSetUri(
                        registration.getProviderDetails().getJwkSetUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(jwks)
                .build();
        // Keep the decoder's JSON type for email_verified. A string is not a verification assertion.
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(new OidcIdTokenValidator(registration)));
        return decoder;
    }

    private static ClientHttpResponse boundedResponse(HttpRequest request, byte[] body, ClientHttpRequestExecution next)
            throws IOException {
        long started = System.nanoTime();
        try (var upstream = next.execute(request, body)) {
            byte[] content = readBoundedBody(upstream, started);
            return new BoundedResponse(
                    upstream.getStatusCode(), upstream.getStatusText(), upstream.getHeaders(), content);
        }
    }

    private static byte[] readBoundedBody(ClientHttpResponse response, long started) throws IOException {
        var output = new ByteArrayOutputStream(BUFFER_SIZE);
        byte[] buffer = new byte[BUFFER_SIZE];
        try (var stream = response.getBody()) {
            int count;
            while ((count = stream.read(buffer)) != -1) {
                if (output.size() + count > RESPONSE_LIMIT) {
                    throw new IOException("Upstream response is too large");
                }
                if (System.nanoTime() - started >= RESPONSE_DEADLINE.toNanos()) {
                    throw new IOException("Upstream response deadline exceeded");
                }
                output.write(buffer, 0, count);
            }
        }
        return output.toByteArray();
    }

    private static boolean isGeneric(ClientRegistration registration) {
        return UpstreamProviderConfiguration.genericId(registration.getRegistrationId());
    }

    private record DecoderEntry(ClientRegistration registration, JwtDecoder decoder) {}

    private record BoundedResponse(
            HttpStatusCode getStatusCode, String getStatusText, HttpHeaders headers, byte[] content)
            implements ClientHttpResponse {
        BoundedResponse {
            headers = HttpHeaders.copyOf(headers);
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.copyOf(headers);
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public void close() {
            // The network response has already closed before the caller reads this in-memory copy.
        }
    }
}
