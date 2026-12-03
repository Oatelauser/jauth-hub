package io.github.oatelauser.jauthhub;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("jauth.session")
record BrowserSessionPolicy(
        @DefaultValue("30m") Duration userIdle,
        @DefaultValue("12h") Duration userAbsolute,
        @DefaultValue("7d") Duration rememberedIdle,
        @DefaultValue("30d") Duration rememberedAbsolute,
        @DefaultValue("15m") Duration adminIdle,
        @DefaultValue("8h") Duration adminAbsolute,
        @DefaultValue("true") boolean adminMfaRequired,
        @DefaultValue("5m") Duration sensitiveFreshness) {

    BrowserSessionPolicy {
        validate(userIdle, userAbsolute);
        validate(rememberedIdle, rememberedAbsolute);
        validate(adminIdle, adminAbsolute);
        if (sensitiveFreshness.toSeconds() < 1) {
            throw new IllegalArgumentException("Sensitive operation authentication freshness must be positive");
        }
    }

    int idleSeconds(boolean admin, boolean remember) {
        return Math.toIntExact(
                select(userIdle, rememberedIdle, adminIdle, admin, remember).toSeconds());
    }

    Duration absolute(boolean admin, boolean remember) {
        return select(userAbsolute, rememberedAbsolute, adminAbsolute, admin, remember);
    }

    private static Duration select(
            Duration ordinary, Duration remembered, Duration privileged, boolean admin, boolean remember) {
        if (admin) {
            return privileged;
        }
        return remember ? remembered : ordinary;
    }

    private static void validate(Duration idle, Duration absolute) {
        if (idle.toSeconds() < 1 || absolute.toSeconds() > Integer.MAX_VALUE || absolute.compareTo(idle) < 0) {
            throw new IllegalArgumentException(
                    "Session idle timeout must be positive and within the absolute lifetime");
        }
    }
}
