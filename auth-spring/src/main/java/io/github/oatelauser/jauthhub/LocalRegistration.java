package io.github.oatelauser.jauthhub;

import static io.github.oatelauser.jauthhub.SignupPolicy.Kind.LOCAL;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class LocalRegistration {

    private static final Duration LINK_LIFETIME = Duration.ofMinutes(15);
    private static final String DELETE_PROOF = "delete from jauth_registration_pending where token_digest = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PasswordEncoder passwords;
    private final RegistrationMailer mail;
    private final RegistrationMailCooldown cooldown;
    private final SignupPolicy signupPolicy;
    private final boolean emailRequired;

    LocalRegistration(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            PasswordEncoder passwords,
            RegistrationMailer mail,
            SignupPolicy signupPolicy,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.passwords = passwords;
        this.mail = mail;
        this.cooldown = new RegistrationMailCooldown(jdbc);
        this.signupPolicy = signupPolicy;
        this.emailRequired = AccountFields.requiresVerifiedEmail(mailPolicy);
    }

    Settings settings() {
        boolean enabled = signupPolicy.enabled(LOCAL);
        return new Settings(enabled, emailRequired, enabled && (!emailRequired || mail.available()));
    }

    Outcome register(String username, String password, String suppliedEmail, String browserId) {
        if (!signupPolicy.enabled(LOCAL)) {
            return Outcome.CLOSED;
        }
        if (!AccountFields.validUsername(username)) {
            return Outcome.INVALID_USERNAME;
        }
        if (!AccountFields.validPassword(password)) {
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
        if (!signupPolicy.enabled(LOCAL) || !emailRequired || browserId == null || !AccountProof.valid(token)) {
            return Outcome.INVALID_VERIFICATION;
        }
        String proofDigest = AccountProof.digest(token);
        try {
            return transactions.execute(status -> finishVerification(proofDigest, AccountProof.digest(browserId)));
        } catch (DuplicateKeyException exception) {
            jdbc.update(DELETE_PROOF, proofDigest);
            return Outcome.CONFLICT;
        }
    }

    private Outcome createWithoutEmail(String username, String password) {
        String hash = passwords.encode(password);
        try {
            return transactions.execute(status -> {
                if (!signupPolicy.lockEnabled(LOCAL)) {
                    return Outcome.CLOSED;
                }
                insertAccount(username, hash, null);
                return Outcome.CREATED;
            });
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
        String token = AccountProof.generate();
        String proofDigest = AccountProof.digest(token);
        Pending pending =
                new Pending(username, passwords.encode(password), address, proofDigest, AccountProof.digest(browserId));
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
        cooldown.reserve(pending.email(), now);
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

    private Outcome finishVerification(String proofDigest, String browserDigest) {
        if (!signupPolicy.lockEnabled(LOCAL)) {
            return Outcome.INVALID_VERIFICATION;
        }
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
