package io.github.oatelauser.jauthhub;

import java.net.URI;
import java.nio.file.Path;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

@ConfigurationProperties("jauth")
record AuthServerProperties(URI issuer, Path dataDir, String signingKeyFile) {

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    AuthServerProperties {
        if (issuer == null
                || issuer.getHost() == null
                || issuer.getRawUserInfo() != null
                || issuer.getRawQuery() != null
                || issuer.getRawFragment() != null
                || !issuer.getRawPath().isEmpty()
                || issuer.getPort() == 0
                || issuer.getPort() > 65535
                || !isSupportedScheme(issuer)) {
            throw new IllegalArgumentException(
                    "jauth.issuer must be an HTTPS origin or a loopback HTTP origin without a trailing slash");
        }
    }

    boolean usesHttps() {
        return "https".equals(issuer.getScheme());
    }

    Path configuredSigningKey() {
        return StringUtils.hasText(signingKeyFile) ? Path.of(signingKeyFile) : null;
    }

    private static boolean isSupportedScheme(URI uri) {
        return "https".equals(uri.getScheme())
                || ("http".equals(uri.getScheme()) && LOOPBACK_HOSTS.contains(uri.getHost()));
    }
}
