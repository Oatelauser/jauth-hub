package io.github.oatelauser.jauthhub;

import com.nimbusds.jose.util.JSONObjectUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.text.ParseException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
final class TrustedOidcDiscovery {

    static final int MAX_ISSUER_LENGTH = 256;
    private static final int MAX_ENDPOINT_LENGTH = 2048;
    private static final int MAX_CONFIGURATION_BYTES = 64 * 1024;
    private static final int MAX_CA_FILE_BYTES = 256 * 1024;
    private static final int HTTPS_PORT = 443;
    private static final int MAX_PORT = 65535;
    private static final int HTTP_OK = 200;
    private static final int READ_BUFFER_BYTES = 4096;
    private static final Duration CONFIGURATION_TIMEOUT = Duration.ofSeconds(10);
    private static final String DISCOVERY_PATH = "/.well-known/openid-configuration";
    private static final String ISSUER_FIELD = "issuer";
    private static final String TOKEN_AUTH_METHODS = "token_endpoint_auth_methods_supported";

    private final Set<String> issuers;
    private final Set<Origin> origins;
    private final ClientHttpRequestFactory requestFactory;

    TrustedOidcDiscovery(
            @Value("${JAUTH_OIDC_ALLOWED_ISSUERS:}") String configuredIssuers,
            @Value("${JAUTH_OIDC_ALLOWED_ORIGINS:}") String configuredOrigins,
            @Value("${JAUTH_OIDC_CA_FILE:}") String configuredCa) {
        this.issuers = values(configuredIssuers);
        this.origins = allowedOrigins(issuers, values(configuredOrigins));
        this.requestFactory = new DiscoveryRequestFactory(origins, socketFactory(configuredCa));
    }

    ClientHttpRequestFactory requestFactory() {
        return requestFactory;
    }

    List<String> allowedIssuers() {
        return issuers.stream().sorted().toList();
    }

    UpstreamProviderStore.Endpoints discover(String issuer) {
        if (!permitsIssuer(issuer)) {
            throw problem(UpstreamConfigurationException.Reason.ISSUER_NOT_ALLOWED);
        }
        String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
        return parse(issuer, read(URI.create(base + DISCOVERY_PATH)));
    }

    boolean permits(String issuer, UpstreamProviderStore.Endpoints endpoints) {
        return permitsIssuer(issuer)
                && permitsEndpoint(endpoints.authorizationUri())
                && permitsEndpoint(endpoints.tokenUri())
                && permitsEndpoint(endpoints.jwkSetUri())
                && (endpoints.userInfoUri() == null || permitsEndpoint(endpoints.userInfoUri()));
    }

    private boolean permitsIssuer(String issuer) {
        return issuer != null && issuers.contains(issuer);
    }

    private boolean permitsEndpoint(URI uri) {
        var origin = origin(uri);
        return origin != null && origins.contains(origin);
    }

    private Map<String, Object> read(URI discoveryUri) {
        try {
            var request = requestFactory.createRequest(discoveryUri, HttpMethod.GET);
            request.getHeaders().setAccept(List.of(MediaType.APPLICATION_JSON));
            try (var response = request.execute()) {
                if (response.getStatusCode().value() != HTTP_OK) {
                    throw problem(UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);
                }
                return readJson(response.getHeaders().getContentType(), response.getBody());
            }
        } catch (IOException ex) {
            throw problem(UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);
        } catch (IllegalArgumentException | ParseException ex) {
            throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
        }
    }

    private static Map<String, Object> readJson(MediaType contentType, InputStream stream)
            throws IOException, ParseException {
        if (contentType == null || !MediaType.APPLICATION_JSON.includes(contentType)) {
            throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
        }
        var output = new ByteArrayOutputStream(READ_BUFFER_BYTES);
        byte[] buffer = new byte[READ_BUFFER_BYTES];
        long started = System.nanoTime();
        int count;
        while ((count = stream.read(buffer)) >= 0) {
            if (System.nanoTime() - started >= CONFIGURATION_TIMEOUT.toNanos()) {
                throw problem(UpstreamConfigurationException.Reason.DISCOVERY_UNAVAILABLE);
            }
            if (output.size() + count > MAX_CONFIGURATION_BYTES) {
                throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
            }
            output.write(buffer, 0, count);
        }
        return JSONObjectUtils.parse(output.toString(StandardCharsets.UTF_8));
    }

    private UpstreamProviderStore.Endpoints parse(String issuer, Map<String, Object> metadata) {
        if (!issuer.equals(metadata.get(ISSUER_FIELD))
                || !supports(metadata, "response_types_supported", "code")
                || !supports(metadata, "id_token_signing_alg_values_supported", "RS256")
                || !supports(metadata, "code_challenge_methods_supported", "S256")) {
            throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
        }
        var endpoints = new UpstreamProviderStore.Endpoints(
                endpoint(metadata.get("authorization_endpoint")),
                endpoint(metadata.get("token_endpoint")),
                endpoint(metadata.get("jwks_uri")),
                optionalEndpoint(metadata.get("userinfo_endpoint")),
                clientSecretPost(metadata));
        return endpoints;
    }

    private URI optionalEndpoint(Object value) {
        return value == null ? null : endpoint(value);
    }

    private URI endpoint(Object value) {
        if (!(value instanceof String address) || address.length() > MAX_ENDPOINT_LENGTH) {
            throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
        }
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException ex) {
            throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
        }
        if (!permitsEndpoint(uri)) {
            throw problem(UpstreamConfigurationException.Reason.ISSUER_NOT_ALLOWED);
        }
        return uri;
    }

    private static boolean supports(Map<String, Object> metadata, String key, String value) {
        return !metadata.containsKey(key) || metadata.get(key) instanceof List<?> values && values.contains(value);
    }

    private static boolean clientSecretPost(Map<String, Object> metadata) {
        if (supports(metadata, TOKEN_AUTH_METHODS, ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue())) {
            return false;
        }
        if (supports(metadata, TOKEN_AUTH_METHODS, ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue())) {
            return true;
        }
        throw problem(UpstreamConfigurationException.Reason.DISCOVERY_INVALID);
    }

    private static Set<String> values(String configured) {
        var values = HashSet.<String>newHashSet(
                StringUtils.commaDelimitedListToSet(configured).size());
        StringUtils.commaDelimitedListToSet(configured).stream()
                .map(String::strip)
                .filter(StringUtils::hasText)
                .forEach(values::add);
        return Set.copyOf(values);
    }

    private static Set<Origin> allowedOrigins(Set<String> issuers, Set<String> additional) {
        var origins = HashSet.<Origin>newHashSet(issuers.size() + additional.size());
        issuers.forEach(value -> origins.add(configuredOrigin(value, true)));
        additional.forEach(value -> origins.add(configuredOrigin(value, false)));
        return Set.copyOf(origins);
    }

    private static Origin configuredOrigin(String value, boolean issuer) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException ex) {
            throw invalidAllowlist();
        }
        Origin origin = origin(uri);
        boolean unexpectedPath = !issuer && StringUtils.hasLength(uri.getRawPath());
        boolean unsupportedIssuer =
                value.length() > MAX_ISSUER_LENGTH || !uri.normalize().equals(uri);
        if (origin == null || uri.getRawQuery() != null || unexpectedPath || unsupportedIssuer) {
            throw invalidAllowlist();
        }
        return origin;
    }

    private static IllegalArgumentException invalidAllowlist() {
        return new IllegalArgumentException("OIDC allowlist entries must be exact HTTPS origins or issuers");
    }

    private static Origin origin(URI uri) {
        if (uri == null
                || !"https".equals(uri.getScheme())
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || uri.getPort() == 0
                || uri.getPort() > MAX_PORT
                || uri.toString().length() > MAX_ENDPOINT_LENGTH) {
            return null;
        }
        int port = uri.getPort() < 0 ? HTTPS_PORT : uri.getPort();
        return new Origin(uri.getHost().toLowerCase(Locale.ROOT), port);
    }

    private static SSLSocketFactory socketFactory(String configuredCa) {
        if (!StringUtils.hasText(configuredCa)) {
            return null;
        }
        Path file = Path.of(configuredCa);
        try {
            if (Files.size(file) > MAX_CA_FILE_BYTES) {
                throw new IOException("OIDC CA file is too large");
            }
            return trustedContext(file).getSocketFactory();
        } catch (IOException | GeneralSecurityException ex) {
            throw new IllegalArgumentException("JAUTH_OIDC_CA_FILE must contain an X.509 CA certificate bundle");
        }
    }

    private static SSLContext trustedContext(Path file) throws IOException, GeneralSecurityException {
        var store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null);
        try (var input = Files.newInputStream(file)) {
            var authorities = CertificateFactory.getInstance("X.509").generateCertificates(input);
            if (authorities.isEmpty()) {
                throw new IOException("OIDC CA bundle is empty");
            }
            int index = 0;
            for (var authority : authorities) {
                store.setCertificateEntry("ca-" + index++, authority);
            }
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(store);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        return tls;
    }

    private static UpstreamConfigurationException problem(UpstreamConfigurationException.Reason reason) {
        return new UpstreamConfigurationException(reason);
    }

    private record Origin(String host, int port) {}

    private static final class DiscoveryRequestFactory extends SimpleClientHttpRequestFactory {

        private final Set<Origin> origins;
        private final SSLSocketFactory sockets;

        private DiscoveryRequestFactory(Set<Origin> origins, SSLSocketFactory sockets) {
            this.origins = origins;
            this.sockets = sockets;
            setProxy(Proxy.NO_PROXY);
            setConnectTimeout(Duration.ofSeconds(3));
            setReadTimeout(Duration.ofSeconds(5));
        }

        @Override
        public ClientHttpRequest createRequest(URI uri, HttpMethod method) throws IOException {
            Origin target = origin(uri);
            if (target == null || !origins.contains(target)) {
                throw new IOException("OIDC endpoint is not approved");
            }
            return super.createRequest(uri, method);
        }

        @Override
        protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
            super.prepareConnection(connection, method);
            // Do not forward protocol credentials to redirects, including at token or profile endpoints.
            connection.setInstanceFollowRedirects(false);
            if (sockets != null && connection instanceof HttpsURLConnection secure) {
                secure.setSSLSocketFactory(sockets);
            }
        }
    }
}
