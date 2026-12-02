package io.github.oatelauser.jauthhub;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
final class ManagedClientCredentials {

    private static final int SECRET_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final Duration overlap;

    ManagedClientCredentials(
            JdbcTemplate jdbc,
            PasswordEncoder passwords,
            @Value("${jauth.developer.secret-overlap:24h}") String overlap) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.overlap = DurationStyle.detectAndParse(overlap);
        if (this.overlap.isNegative() || this.overlap.isZero()) {
            throw new IllegalArgumentException("Client secret overlap must be positive");
        }
    }

    IssuedSecret initialize(String clientId) {
        return insertCurrent(clientId, now(), null);
    }

    IssuedSecret rotate(String clientId) {
        OffsetDateTime time = now();
        CredentialStatus status = status(clientId, time);
        if (status.previousValidUntil() != null) {
            throw new ClientRegistryException(ClientRegistryException.Reason.ROTATION_IN_PROGRESS);
        }
        OffsetDateTime previousValidUntil = time.plus(overlap);
        jdbc.update("delete from jauth_oauth_client_credential where client_id = ? and slot = 'previous'", clientId);
        int updated = jdbc.update("""
                update jauth_oauth_client_credential set slot = 'previous', expires_at = ?
                where client_id = ? and slot = 'current'
                """, previousValidUntil, clientId);
        if (updated != 1) {
            throw new ClientRegistryException(ClientRegistryException.Reason.SECRET_UNAVAILABLE);
        }
        return insertCurrent(clientId, time, previousValidUntil);
    }

    IssuedSecret replace(String clientId) {
        jdbc.update("delete from jauth_oauth_client_credential where client_id = ?", clientId);
        return initialize(clientId);
    }

    List<String> activeHashes(String clientId) {
        return jdbc.queryForList("""
                select credential.secret_hash from jauth_oauth_client_credential credential
                join jauth_oauth_client client on client.id = credential.client_id
                where client.id = ? and client.enabled = true
                    and (credential.expires_at is null or credential.expires_at > ?) order by credential.slot
                """, String.class, clientId, now());
    }

    CredentialStatus status(String clientId) {
        return status(clientId, now());
    }

    String hash(String value) {
        return "{bcrypt}" + passwords.encode(value);
    }

    static String issueValue() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private IssuedSecret insertCurrent(String clientId, OffsetDateTime time, OffsetDateTime previousValidUntil) {
        String value = issueValue();
        jdbc.update("""
                insert into jauth_oauth_client_credential (client_id, slot, secret_hash, issued_at)
                values (?, 'current', ?, ?)
                """, clientId, hash(value), time);
        return new IssuedSecret(value, previousValidUntil);
    }

    private CredentialStatus status(String clientId, OffsetDateTime time) {
        List<Lease> leases = jdbc.query(
                """
                select issued_at, expires_at from jauth_oauth_client_credential
                where client_id = ? and (expires_at is null or expires_at > ?)
                """,
                (row, index) -> new Lease(
                        row.getObject("issued_at", OffsetDateTime.class),
                        row.getObject("expires_at", OffsetDateTime.class)),
                clientId,
                time);
        OffsetDateTime currentIssued = null;
        OffsetDateTime previousExpiry = null;
        for (Lease lease : leases) {
            if (lease.expiresAt() == null) {
                currentIssued = lease.issuedAt();
            } else {
                previousExpiry = lease.expiresAt();
            }
        }
        return new CredentialStatus(currentIssued, previousExpiry);
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    record IssuedSecret(String value, OffsetDateTime previousValidUntil) {
        @Override
        public String toString() {
            return "IssuedSecret[previousValidUntil=" + previousValidUntil + "]";
        }
    }

    record CredentialStatus(OffsetDateTime currentIssuedAt, OffsetDateTime previousValidUntil) {}

    private record Lease(OffsetDateTime issuedAt, OffsetDateTime expiresAt) {}
}
