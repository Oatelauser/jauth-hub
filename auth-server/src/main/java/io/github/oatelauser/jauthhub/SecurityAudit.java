package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
@EnableScheduling
final class SecurityAudit {

    private static final Logger LOGGER = LoggerFactory.getLogger(SecurityAudit.class);
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_ACCOUNT_ID_LENGTH = 36;
    private static final int MAX_CLIENT_ID_LENGTH = 100;
    private static final int MAX_PROVIDER_ID_LENGTH = 64;
    private static final int MAX_CURSOR_LENGTH = 128;
    private static final int MAX_AGENT_INPUT_LENGTH = 512;
    private static final int CLEANUP_BATCH_SIZE = 5_000;
    private static final int MAX_CLEANUP_BATCHES = 20;
    private static final char CURSOR_SEPARATOR = '|';
    private static final Duration CURSOR_CLOCK_TOLERANCE = Duration.ofDays(1);
    private static final Pattern EVENT_TYPE = Pattern.compile("[a-z][a-z0-9_.-]{0,95}");
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z0-9_.:-]+");
    private static final Pattern IP_ADDRESS = Pattern.compile("[0-9a-fA-F:.]{1,45}");
    private static final Pattern AGENT_PRODUCT = Pattern.compile(
            "\\b(?:Chrome|Chromium|CriOS|Edg|Firefox|Safari|curl|Wget|Java(?:-http-client)?|okhttp|PostmanRuntime)"
                    + "/[0-9]{1,4}(?:\\.[0-9]{1,4}){0,3}(?![0-9.])");
    private static final String SELECT_PAGE = """
            select event_id, event_type, actor_account_id, target_account_id, registered_client_id, provider_id,
                   occurred_at, peer_ip, user_agent
            from jauth_security_audit
            where occurred_at >= ?
              and (? or event_type = ?)
              and (? or actor_account_id = ?)
              and (? or target_account_id = ?)
              and (? or occurred_at < ? or (occurred_at = ? and event_id < ?))
            order by occurred_at desc, event_id desc
            limit ?
            """;

    private final JdbcTemplate jdbc;
    private final Duration retention;
    private final Clock clock;

    @Autowired
    SecurityAudit(
            JdbcTemplate jdbc,
            @Value("${JAUTH_AUDIT_RETENTION_DAYS:${jauth.audit.retention-days:180}}") int retentionDays) {
        this(jdbc, retentionDays, Clock.systemUTC());
    }

    SecurityAudit(JdbcTemplate jdbc, int retentionDays, Clock clock) {
        if (retentionDays < 1) {
            throw new IllegalArgumentException("Audit retention days must be positive");
        }
        this.jdbc = jdbc;
        this.retention = Duration.ofDays(retentionDays);
        this.clock = clock;
    }

    void record(String eventType, String actorAccountId, String targetAccountId) {
        record(eventType, actorAccountId, targetAccountId, null, null);
    }

    void record(
            String eventType,
            String actorAccountId,
            String targetAccountId,
            String registeredClientId,
            String providerId) {
        if (eventType == null || !EVENT_TYPE.matcher(eventType).matches()) {
            throw new IllegalArgumentException("Invalid security audit event");
        }
        validateAccounts(actorAccountId, targetAccountId);
        validateId(registeredClientId, MAX_CLIENT_ID_LENGTH);
        validateId(providerId, MAX_PROVIDER_ID_LENGTH);
        var metadata = requestMetadata();
        // Use the caller's JDBC transaction so failed security changes cannot leave success events.
        jdbc.update(
                """
                insert into jauth_security_audit
                    (event_id, event_type, actor_account_id, target_account_id, registered_client_id, provider_id,
                     peer_ip, user_agent)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID().toString(),
                eventType,
                actorAccountId,
                targetAccountId,
                registeredClientId,
                providerId,
                metadata.peerIp(),
                metadata.userAgent());
    }

    Page page(String eventType, String actorAccountId, String targetAccountId, String cursor, Integer requestedLimit) {
        if (eventType != null && !EVENT_TYPE.matcher(eventType).matches()) {
            throw new IllegalArgumentException("Invalid security audit event filter");
        }
        validateAccounts(actorAccountId, targetAccountId);
        int limit = pageLimit(requestedLimit);
        Instant now = clock.instant();
        Instant cutoff = now.minus(retention);
        var before = decodeCursor(cursor, now);
        if (before != null && before.occurredAt().isBefore(cutoff)) {
            return new Page(List.of(), null);
        }
        OffsetDateTime beforeTime = atUtc(before == null ? cutoff : before.occurredAt());
        // Keeping the tie-breaker and timestamp in the cursor lets pagination continue after a cleanup.
        List<Entry> entries = jdbc.query(
                SELECT_PAGE,
                SecurityAudit::entry,
                atUtc(cutoff),
                eventType == null,
                eventType,
                actorAccountId == null,
                actorAccountId,
                targetAccountId == null,
                targetAccountId,
                before == null,
                beforeTime,
                beforeTime,
                before == null ? null : before.eventId(),
                limit + 1);
        return boundedPage(entries, limit);
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
    void cleanup() {
        int removed = purgeExpired();
        if (removed > 0) {
            LOGGER.info("Removed {} expired security audit records", removed);
        }
    }

    int purgeExpired() {
        var cutoff = atUtc(clock.instant().minus(retention));
        int total = 0;
        for (int batch = 0; batch < MAX_CLEANUP_BATCHES; batch++) {
            int removed = jdbc.update("""
                    delete from jauth_security_audit
                    where event_id in (
                        select event_id from jauth_security_audit where occurred_at < ?
                        order by occurred_at, event_id limit ?
                    )
                    """, cutoff, CLEANUP_BATCH_SIZE);
            total += removed;
            if (removed < CLEANUP_BATCH_SIZE) {
                break;
            }
        }
        return total;
    }

    private static Page boundedPage(List<Entry> entries, int limit) {
        if (entries.size() <= limit) {
            return new Page(List.copyOf(entries), null);
        }
        List<Entry> slice = List.copyOf(entries.subList(0, limit));
        var last = slice.getLast();
        String position = last.occurredAt().toString() + CURSOR_SEPARATOR + last.eventId();
        String cursor =
                Base64.getUrlEncoder().withoutPadding().encodeToString(position.getBytes(StandardCharsets.US_ASCII));
        return new Page(slice, cursor);
    }

    private static Cursor decodeCursor(String cursor, Instant now) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        if (cursor.length() > MAX_CURSOR_LENGTH) {
            throw invalidCursor();
        }
        try {
            String position = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
            int separator = position.indexOf(CURSOR_SEPARATOR);
            if (separator < 1) {
                throw invalidCursor();
            }
            Instant occurredAt = Instant.parse(position.substring(0, separator));
            String eventId = position.substring(separator + 1);
            validateId(eventId, MAX_ACCOUNT_ID_LENGTH);
            if (occurredAt.isAfter(now.plus(CURSOR_CLOCK_TOLERANCE))) {
                throw invalidCursor();
            }
            return new Cursor(occurredAt, eventId);
        } catch (IllegalArgumentException | DateTimeException ex) {
            throw invalidCursor();
        }
    }

    private static IllegalArgumentException invalidCursor() {
        return new IllegalArgumentException("Invalid security audit cursor");
    }

    private static int pageLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_PAGE_SIZE;
        }
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid security audit page size");
        }
        return limit;
    }

    private static void validateAccounts(String actorAccountId, String targetAccountId) {
        validateId(actorAccountId, MAX_ACCOUNT_ID_LENGTH);
        validateId(targetAccountId, MAX_ACCOUNT_ID_LENGTH);
    }

    private static void validateId(String value, int limit) {
        if (value == null) {
            return;
        }
        if (value.length() > limit || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid security audit identifier");
        }
    }

    private static Metadata requestMetadata() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            var request = attributes.getRequest();
            return new Metadata(peerIp(request.getRemoteAddr()), userAgent(request.getHeader("User-Agent")));
        }
        return new Metadata(null, null);
    }

    private static String peerIp(String remote) {
        // Forwarded headers are not authoritative for the network peer.
        return remote != null && IP_ADDRESS.matcher(remote).matches() ? remote : null;
    }

    private static String userAgent(String header) {
        if (header == null) {
            return null;
        }
        // Only retain a known product and version, excluding arbitrary client-supplied comments and URLs.
        var products = AGENT_PRODUCT.matcher(header).region(0, Math.min(header.length(), MAX_AGENT_INPUT_LENGTH));
        return products.find() ? products.group() : null;
    }

    private static OffsetDateTime atUtc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Entry entry(ResultSet row, int index) throws SQLException {
        return new Entry(
                row.getString("event_id"),
                row.getString("event_type"),
                row.getString("actor_account_id"),
                row.getString("target_account_id"),
                row.getString("registered_client_id"),
                row.getString("provider_id"),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                row.getString("peer_ip"),
                row.getString("user_agent"));
    }

    record Entry(
            String eventId,
            String eventType,
            String actorAccountId,
            String targetAccountId,
            String registeredClientId,
            String providerId,
            Instant occurredAt,
            String peerIp,
            String userAgent) {}

    record Page(List<Entry> entries, String nextCursor) {}

    private record Cursor(Instant occurredAt, String eventId) {}

    private record Metadata(String peerIp, String userAgent) {}
}
