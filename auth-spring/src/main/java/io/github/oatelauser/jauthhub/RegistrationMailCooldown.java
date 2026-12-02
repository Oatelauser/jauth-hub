package io.github.oatelauser.jauthhub;

import java.time.Duration;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.JdbcTemplate;

final class RegistrationMailCooldown {

    private static final Duration RETRY_DELAY = Duration.ofMinutes(1);
    private static final Duration RETENTION = Duration.ofMinutes(15);
    private final JdbcTemplate jdbc;

    RegistrationMailCooldown(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void reserve(String email, OffsetDateTime now) {
        jdbc.update("delete from jauth_registration_mail_cooldown where requested_at < ?", now.minus(RETENTION));
        // A new send allowance does not replace another browser's pending link.
        int changed = jdbc.update("""
                update jauth_registration_mail_cooldown set requested_at = ? where email = ? and requested_at <= ?
                """, now, email, now.minus(RETRY_DELAY));
        if (changed == 0) {
            jdbc.update("insert into jauth_registration_mail_cooldown (email, requested_at) values (?, ?)", email, now);
        }
    }
}
