package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

@Component
final class PublicEndpointCors implements CorsConfigurationSource {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final int MAX_ORIGIN_LENGTH = 512;
    private static final int HTTPS_PORT = 443;
    private static final int HTTP_PORT = 80;
    private final JdbcTemplate jdbc;
    private final AuthorizationServerSettings settings;

    PublicEndpointCors(JdbcTemplate jdbc, AuthorizationServerSettings settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    @Override
    public CorsConfiguration getCorsConfiguration(HttpServletRequest request) {
        String path = request.getServletPath();
        boolean token = settings.getTokenEndpoint().equals(path);
        if (!token && !settings.getOidcUserInfoEndpoint().equals(path)) {
            return null;
        }
        String supplied = request.getHeader(HttpHeaders.ORIGIN);
        if (supplied == null) {
            return null;
        }
        var cors = new CorsConfiguration();
        if (!isRegisteredOrigin(supplied)) {
            return cors;
        }
        cors.setAllowedOrigins(List.of(supplied));
        cors.setAllowedMethods(token ? List.of("POST") : List.of("GET", "POST"));
        cors.setAllowedHeaders(
                token
                        ? List.of(HttpHeaders.CONTENT_TYPE)
                        : List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE));
        cors.setAllowCredentials(false);
        cors.setMaxAge(Duration.ofMinutes(1));
        return cors;
    }

    private boolean isRegisteredOrigin(String supplied) {
        URI parsed = parseOrigin(supplied);
        if (parsed == null) {
            return false;
        }
        return !jdbc.queryForList("""
                select r.client_id
                from jauth_oauth_redirect r
                join jauth_oauth_client c on c.id = r.client_id
                where r.browser_origin = ? and c.enabled = true and c.client_kind = 'PUBLIC'
                fetch first 1 rows only
                """, String.class, originOf(parsed)).isEmpty();
    }

    private static URI parseOrigin(String supplied) {
        if (supplied.length() > MAX_ORIGIN_LENGTH) {
            return null;
        }
        try {
            URI uri = URI.create(supplied);
            String host = uri.getHost();
            boolean trustedScheme = "https".equals(uri.getScheme())
                    || ("http".equals(uri.getScheme()) && host != null && LOOPBACK.contains(host));
            if (!trustedScheme
                    || host == null
                    || uri.getRawUserInfo() != null
                    || !uri.getRawPath().isEmpty()
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                return null;
            }
            return uri;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String originOfRedirect(String redirect) {
        return originOf(URI.create(redirect));
    }

    private static String originOf(URI uri) {
        int defaultPort = "https".equals(uri.getScheme()) ? HTTPS_PORT : HTTP_PORT;
        int port = uri.getPort();
        String origin = uri.getScheme() + "://" + uri.getHost().toLowerCase(Locale.ROOT);
        return port < 0 || port == defaultPort ? origin : origin + ":" + port;
    }
}
