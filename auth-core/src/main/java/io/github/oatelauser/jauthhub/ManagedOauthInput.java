package io.github.oatelauser.jauthhub;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class ManagedOauthInput {

    private static final int NAME_MAX = 120;
    private static final int DESCRIPTION_MAX = 500;
    private static final int URI_MAX = 2048;
    private static final int HTTPS_PORT = 443;
    private static final int HTTP_PORT = 80;
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,99}");

    private ManagedOauthInput() {}

    static String name(String value) {
        if (value == null || !validText(value.strip(), NAME_MAX)) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_NAME);
        }
        return value.strip();
    }

    static String description(String value) {
        if (value == null || !validText(value.strip(), DESCRIPTION_MAX)) {
            throw new ClientRegistryException(ClientRegistryException.Reason.INVALID_SCOPE);
        }
        return value.strip();
    }

    static boolean validIdentifier(String value) {
        return value != null && IDENTIFIER.matcher(value).matches();
    }

    static void checkRedirect(String value, boolean allowLoopback) {
        if (value == null
                || value.length() > URI_MAX
                || value.contains("*")
                || value.toLowerCase(Locale.ROOT).contains("%2a")) {
            throw invalidRedirect();
        }
        try {
            URI uri = URI.create(value);
            if (!validRedirect(uri, allowLoopback)) {
                throw invalidRedirect();
            }
        } catch (IllegalArgumentException invalid) {
            throw invalidRedirect();
        }
    }

    static String originOf(URI uri) {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        int defaultPort = "https".equals(scheme) ? HTTPS_PORT : HTTP_PORT;
        int port = uri.getPort();
        String origin = scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT);
        return port < 0 || port == defaultPort ? origin : origin + ":" + port;
    }

    private static boolean validRedirect(URI uri, boolean allowLoopback) {
        if (uri.toASCIIString().length() > URI_MAX
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || uri.getPort() == 0
                || uri.getPort() > 65535) {
            return false;
        }
        return "https".equalsIgnoreCase(uri.getScheme())
                || (allowLoopback
                        && "http".equalsIgnoreCase(uri.getScheme())
                        && LOOPBACK.contains(uri.getHost().toLowerCase(Locale.ROOT)));
    }

    private static boolean validText(String value, int limit) {
        return !value.isEmpty() && value.length() <= limit && value.chars().noneMatch(Character::isISOControl);
    }

    private static ClientRegistryException invalidRedirect() {
        return new ClientRegistryException(ClientRegistryException.Reason.INVALID_REDIRECTS);
    }
}
