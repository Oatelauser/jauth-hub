package io.github.oatelauser.jauthhub;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("jauth.tokens")
record TokenLifetimePolicy(
        @DefaultValue("10m") Duration accessLifetime,
        @DefaultValue("7d") Duration refreshIdle,
        @DefaultValue("30d") Duration refreshAbsolute) {

    TokenLifetimePolicy {
        if (accessLifetime.toSeconds() < 1
                || refreshIdle.toSeconds() < 1
                || refreshAbsolute.compareTo(refreshIdle) < 0) {
            throw new IllegalArgumentException(
                    "Token lifetimes must be positive and refresh idle must fit within its absolute lifetime");
        }
    }
}
