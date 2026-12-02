package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BrowserSessionLifetimeFilterTest {

    @Test
    void expiresAtAbsoluteDeadline() {
        Instant signedIn = Instant.now();
        Instant deadline = signedIn.plus(Duration.ofHours(12));
        var details = Map.of(BrowserSessionLifetimeFilter.AUTH_TIME, signedIn.toString());

        assertThat(BrowserSessionLifetimeFilter.isLive(details, deadline.minusNanos(1)))
                .isTrue();
        assertThat(BrowserSessionLifetimeFilter.isLive(details, deadline)).isFalse();
        assertThat(BrowserSessionLifetimeFilter.isLive(details, deadline.plusSeconds(1)))
                .isFalse();
    }

    @Test
    void rejectsMissingMalformedOrFutureLoginTime() {
        Instant now = Instant.now();

        assertThat(BrowserSessionLifetimeFilter.isLive(null, now)).isFalse();
        assertThat(BrowserSessionLifetimeFilter.isLive(Map.of(BrowserSessionLifetimeFilter.AUTH_TIME, "invalid"), now))
                .isFalse();
        assertThat(BrowserSessionLifetimeFilter.isLive(
                        Map.of(
                                BrowserSessionLifetimeFilter.AUTH_TIME,
                                now.plusSeconds(1).toString()),
                        now))
                .isFalse();
    }
}
