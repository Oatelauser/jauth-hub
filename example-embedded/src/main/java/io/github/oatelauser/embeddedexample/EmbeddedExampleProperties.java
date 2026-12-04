package io.github.oatelauser.embeddedexample;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * Host and authorization listener settings for the example.
 *
 * @author JAuth Hub contributors
 */
@ConfigurationProperties("example-embedded")
record EmbeddedExampleProperties(
        String issuer,
        int authPort,
        String authDataDirectory,
        String authUiDirectory,
        String accountFile,
        String redirectUri,
        String webClientSecret,
        String resourceClientSecret) {

    EmbeddedExampleProperties {
        if (!StringUtils.hasText(webClientSecret)
                || !StringUtils.hasText(resourceClientSecret)
                || webClientSecret.equals(resourceClientSecret)) {
            throw new IllegalArgumentException(
                    "Set different values for EMBEDDED_WEB_CLIENT_SECRET and EMBEDDED_RESOURCE_CLIENT_SECRET");
        }
    }

    @Override
    public String toString() {
        return "EmbeddedExampleProperties[issuer=" + issuer + ", authPort=" + authPort + "]";
    }
}
