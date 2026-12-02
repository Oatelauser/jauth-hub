package io.github.oatelauser.jauthhub;

import com.nimbusds.jose.jwk.RSAKey;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class SigningKeyStore {

    private final JdbcTemplate jdbc;

    SigningKeyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Control lockControl() {
        return Objects.requireNonNull(jdbc.queryForObject(
                """
                select active_kid, activated_at, staged_kid
                from jauth_signing_control where marker_id = 1 for update
                """,
                (row, index) -> new Control(
                        row.getString("active_kid"),
                        row.getObject("activated_at", OffsetDateTime.class),
                        row.getString("staged_kid"))));
    }

    Optional<MountedKey> activeKey() {
        return jdbc
                .query(
                        """
                select k.kid, k.file_name, k.published_at
                from jauth_signing_key k join jauth_signing_control c on c.active_kid = k.kid
                where k.compromised = false
                """,
                        (row, index) -> new MountedKey(
                                row.getString("kid"),
                                row.getString("file_name"),
                                row.getObject("published_at", OffsetDateTime.class)))
                .stream()
                .findFirst();
    }

    boolean managedCatalogInitialized() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select active_kid is not null from jauth_signing_control where marker_id = 1
                """, Boolean.class));
    }

    Optional<MountedKey> key(String kid) {
        return jdbc
                .query(
                        """
                select kid, file_name, published_at from jauth_signing_key where kid = ?
                """,
                        (row, index) -> new MountedKey(
                                row.getString("kid"),
                                row.getString("file_name"),
                                row.getObject("published_at", OffsetDateTime.class)),
                        kid)
                .stream()
                .findFirst();
    }

    List<String> publishedKeys(OffsetDateTime now) {
        return jdbc.queryForList("""
                select k.public_jwk from jauth_signing_key k cross join jauth_signing_control c
                where k.compromised = false
                    and (k.kid = c.active_kid or k.kid = c.staged_kid or k.verification_until > ?)
                order by k.published_at, k.kid
                """, String.class, now);
    }

    void addKey(RSAKey key, String fileName, OffsetDateTime now) {
        jdbc.update("""
                insert into jauth_signing_key (kid, public_jwk, file_name, published_at)
                values (?, ?, ?, ?)
                """, key.getKeyID(), key.toPublicJWK().toJSONString(), fileName, now);
    }

    void stage(String kid) {
        jdbc.update("update jauth_signing_control set staged_kid = ? where marker_id = 1", kid);
    }

    void switchActive(String kid, OffsetDateTime now, String remainingStage) {
        jdbc.update("""
                update jauth_signing_control set active_kid = ?, activated_at = ?,
                    staged_kid = ? where marker_id = 1
                """, kid, now, remainingStage);
    }

    void retainVerification(String kid, OffsetDateTime until) {
        jdbc.update("update jauth_signing_key set verification_until = ? where kid = ?", until, kid);
    }

    void compromise(String kid) {
        jdbc.update("update jauth_signing_key set compromised = true, verification_until = null where kid = ?", kid);
    }

    boolean operationApplied(String id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from jauth_signing_operation where operation_id = ?)
                """, Boolean.class, id));
    }

    void rememberOperation(String id) {
        jdbc.update("insert into jauth_signing_operation (operation_id) values (?)", id);
    }

    void audit(String event, String kid) {
        jdbc.update(
                "insert into jauth_security_audit (event_id, event_type, signing_kid) values (?, ?, ?)",
                UUID.randomUUID().toString(),
                event,
                kid);
    }

    record MountedKey(String kid, String fileName, OffsetDateTime publishedAt) {}

    record Control(String activeKid, OffsetDateTime activatedAt, String stagedKid) {}
}
