package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class LocalRegistration {

    private static final int PASSWORD_MIN_CHARACTERS = 12;
    private static final int BCRYPT_MAX_BYTES = 72;
    private static final int TOKEN_BYTES = 32;
    private static final Duration LINK_LIFETIME = Duration.ofMinutes(15);
    private static final Duration MAIL_RETRY_DELAY = Duration.ofMinutes(1);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final String DELETE_PROOF = "delete from jauth_registration_pending where token_digest = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PasswordEncoder passwords;
    private final RegistrationMailer mail;
    private final boolean enabled;
    private final boolean emailRequired;

    LocalRegistration(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            PasswordEncoder passwords,
            RegistrationMailer mail,
            @Value("${JAUTH_LOCAL_SIGNUP_ENABLED:false}") boolean enabled,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.passwords = passwords;
        this.mail = mail;
        this.enabled = enabled;
        this.emailRequired = AccountFields.requiresVerifiedEmail(mailPolicy);
    }

    Settings settings() {
        return new Settings(enabled, emailRequired, enabled && (!emailRequired || mail.available()));
    }

    Outcome register(String username, String password, String suppliedEmail, String browserId) {
        if (!enabled) {
            return Outcome.CLOSED;
        }
        if (!AccountFields.validUsername(username)) {
            return Outcome.INVALID_USERNAME;
        }
        if (!validPassword(password)) {
            return Outcome.INVALID_PASSWORD;
        }
        if (!emailRequired) {
            return createWithoutEmail(username, password);
        }
        String address = AccountFields.verifiedEmail(suppliedEmail);
        if (address == null) {
            return Outcome.INVALID_EMAIL;
        }
        if (!mail.available() || browserId == null) {
            return Outcome.MAIL_UNAVAILABLE;
        }
        return startVerification(username, password, address, browserId);
    }

    Outcome verify(String token, String browserId) {
        if (!enabled
                || !emailRequired
                || token == null
                || browserId == null
                || !TOKEN.matcher(token).matches()) {
            return Outcome.INVALID_VERIFICATION;
        }
        String proofDigest = digest(token);
        try {
            return transactions.execute(status -> finishVerification(proofDigest, digest(browserId)));
        } catch (DuplicateKeyException exception) {
            jdbc.update(DELETE_PROOF, proofDigest);
            return Outcome.CONFLICT;
        }
    }

    private Outcome createWithoutEmail(String username, String password) {
        try {
            insertAccount(username, passwords.encode(password), null);
            return Outcome.CREATED;
        } catch (DuplicateKeyException exception) {
            return Outcome.CONFLICT;
        }
    }

    private Outcome startVerification(String username, String password, String address, String browserId) {
        if (hasUsername(username)) {
            return Outcome.CONFLICT;
        }
        if (hasEmail(address)) {
            return Outcome.VERIFICATION_SENT;
        }
        String token = freshToken();
        String proofDigest = digest(token);
        Pending pending = new Pending(username, passwords.encode(password), address, proofDigest, digest(browserId));
        if (!remember(pending)) {
            return Outcome.VERIFICATION_SENT;
        }
        if (mail.send(address, token)) {
            return Outcome.VERIFICATION_SENT;
        }
        jdbc.update(DELETE_PROOF, proofDigest);
        return Outcome.MAIL_UNAVAILABLE;
    }

    private boolean remember(Pending pending) {
        try {
            transactions.executeWithoutResult(status -> savePending(pending));
            return true;
        } catch (DuplicateKeyException exception) {
            // The other instance's transaction won the right to send an email for this address.
            return false;
        }
    }

    private void savePending(Pending pending) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime expiresAt = now.plus(LINK_LIFETIME);
        jdbc.update("delete from jauth_registration_pending where expires_at <= ?", now);
        jdbc.update("delete from jauth_registration_mail_cooldown where requested_at < ?", now.minus(LINK_LIFETIME));
        reserveEmail(pending.email(), now);
        jdbc.update(
                """
                insert into jauth_registration_pending
                (username, password_hash, token_digest, browser_digest, expires_at, email)
                values (?, ?, ?, ?, ?, ?)
                """,
                pending.username(),
                pending.passwordHash(),
                pending.proofDigest(),
                pending.browserDigest(),
                expiresAt,
                pending.email());
    }

    private void reserveEmail(String email, OffsetDateTime now) {
        // A new request can use the send allowance without invalidating another browser's existing link.
        int changed = jdbc.update("""
                update jauth_registration_mail_cooldown set requested_at = ? where email = ? and requested_at <= ?
                """, now, email, now.minus(MAIL_RETRY_DELAY));
        if (changed == 0) {
            jdbc.update("insert into jauth_registration_mail_cooldown (email, requested_at) values (?, ?)", email, now);
        }
    }

    private Outcome finishVerification(String proofDigest, String browserDigest) {
        var matched = jdbc
                .query(
                        """
                        select username, password_hash, email
                        from jauth_registration_pending
                        where token_digest = ? and browser_digest = ? and expires_at > ?
                        for update
                        """,
                        (row, index) -> new AccountCandidate(
                                row.getString("username"), row.getString("password_hash"), row.getString("email")),
                        proofDigest,
                        browserDigest,
                        OffsetDateTime.now(ZoneOffset.UTC))
                .stream()
                .findFirst();
        if (matched.isEmpty()) {
            return Outcome.INVALID_VERIFICATION;
        }
        AccountCandidate candidate = matched.get();
        insertAccount(candidate.username(), candidate.passwordHash(), candidate.email());
        jdbc.update(DELETE_PROOF, proofDigest);
        return Outcome.CREATED;
    }

    private boolean hasUsername(String username) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from jauth_local_account where username = ?)", Boolean.class, username));
    }

    private boolean hasEmail(String email) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from jauth_local_account where verified_email = ?)", Boolean.class, email));
    }

    private void insertAccount(String username, String passwordHash, String email) {
        jdbc.update("""
                insert into jauth_local_account (id, username, password_hash, enabled, verified_email)
                values (?, ?, ?, true, ?)
                """, UUID.randomUUID().toString(), username, passwordHash, email);
    }

    private static boolean validPassword(String password) {
        return password != null
                && password.length() <= BCRYPT_MAX_BYTES
                && password.codePointCount(0, password.length()) >= PASSWORD_MIN_CHARACTERS
                && password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
    }

    private static String freshToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    record Settings(boolean enabled, boolean emailRequired, boolean available) {}

    private record Pending(
            String username, String passwordHash, String email, String proofDigest, String browserDigest) {}

    private record AccountCandidate(String username, String passwordHash, String email) {}

    enum Outcome {
        /** Account creation has committed and the user can sign in. */
        CREATED,
        /** Return the same request result when a submitted email is already owned or pending. */
        VERIFICATION_SENT,
        /** The deployment has closed local account creation. */
        CLOSED,
        /** The account name cannot be used as a local identifier. */
        INVALID_USERNAME,
        /** The password fails the minimum length or the BCrypt byte limit. */
        INVALID_PASSWORD,
        /** The verified-email policy needs a usable mailbox address. */
        INVALID_EMAIL,
        /** The one-time link is invalid for the session, expired, or already consumed. */
        INVALID_VERIFICATION,
        /** A uniqueness constraint prevents using the selected account name or mailbox. */
        CONFLICT,
        /** The deployment could not issue a verification email. */
        MAIL_UNAVAILABLE
    }
}
