package io.github.oatelauser.jauthhub;

import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
final class RequestRateLimits {

    private static final long SECONDS_PER_WINDOW = Duration.ofMinutes(1).toSeconds();
    private static final int PREVIOUS_WINDOWS_TO_KEEP = 2;
    private static final String COUNT = """
            select request_count from jauth_rate_window where bucket_digest = ? and window_number = ?
            """;
    private static final String INCREMENT = """
            update jauth_rate_window set request_count = request_count + 1
            where bucket_digest = ? and window_number = ? and request_count < ?
            """;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    RequestRateLimits(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    RequestRateLimits(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The caller checks quotas before opening a protocol or account transaction. */
    Attempt take(String bucket, int limit) {
        String digest = AccountProof.digest(bucket);
        long now = clock.instant().getEpochSecond();
        long window = now / SECONDS_PER_WINDOW;
        boolean accepted = increment(digest, window, limit);
        var count = count(digest, window);
        boolean capacityAvailable = count == null || count < limit;
        if (!accepted && capacityAvailable) {
            // A concurrent insert can make the window visible between the first update and the read.
            accepted = count == null ? startWindow(digest, window, limit) : increment(digest, window, limit);
            count = count(digest, window);
        }
        int remaining = count == null ? 0 : Math.max(0, limit - count);
        long resetAt = (window + 1) * SECONDS_PER_WINDOW;
        return new Attempt(accepted, limit, remaining, resetAt, resetAt - now);
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    void cleanup() {
        long window = clock.instant().getEpochSecond() / SECONDS_PER_WINDOW;
        jdbc.update("delete from jauth_rate_window where window_number < ?", window - PREVIOUS_WINDOWS_TO_KEEP);
    }

    private boolean startWindow(String digest, long window, int limit) {
        try {
            jdbc.update("""
                    insert into jauth_rate_window (bucket_digest, window_number, request_count) values (?, ?, 1)
                    """, digest, window);
            return true;
        } catch (DuplicateKeyException duplicate) {
            // Another instance opened the same window while this request was observing it.
            return increment(digest, window, limit);
        }
    }

    private boolean increment(String digest, long window, int limit) {
        return jdbc.update(INCREMENT, digest, window, limit) > 0;
    }

    private Integer count(String digest, long window) {
        return jdbc.queryForList(COUNT, Integer.class, digest, window).stream()
                .findFirst()
                .orElse(null);
    }

    record Attempt(boolean accepted, int limit, int remaining, long resetAt, long retryAfter) {}
}
