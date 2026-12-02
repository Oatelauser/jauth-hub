package io.github.oatelauser.jauthhub;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.StringUtils;

@ConfigurationProperties("jauth.signing")
record SigningKeyProperties(
        String keyDirectory,
        String operationFile,
        @DefaultValue("90d") Duration rotationInterval) {

    static final Duration JWKS_CACHE = Duration.ofMinutes(5);
    static final Duration ID_TOKEN_LIFETIME = Duration.ofMinutes(5);
    private static final Duration VERIFIER_SKEW = Duration.ofMinutes(1);
    static final Duration RETIREMENT_WINDOW =
            ID_TOKEN_LIFETIME.plus(VERIFIER_SKEW).plus(JWKS_CACHE);

    SigningKeyProperties {
        if (rotationInterval.isZero() || rotationInterval.isNegative()) {
            throw new IllegalArgumentException("The signing rotation interval must be positive");
        }
        if (StringUtils.hasText(operationFile) && !StringUtils.hasText(keyDirectory)) {
            throw new IllegalArgumentException("A signing operation requires a mounted signing key directory");
        }
    }

    Path directory() {
        return StringUtils.hasText(keyDirectory)
                ? Path.of(keyDirectory).toAbsolutePath().normalize()
                : null;
    }

    Path operation() {
        return StringUtils.hasText(operationFile) ? Path.of(operationFile) : null;
    }
}
