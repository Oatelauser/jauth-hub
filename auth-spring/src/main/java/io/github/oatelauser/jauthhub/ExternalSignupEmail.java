package io.github.oatelauser.jauthhub;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class ExternalSignupEmail {

    private static final RowMapper<Draft> READ_DRAFT = (row, index) -> new Draft(
            new Candidate(row.getString("username"), row.getString("email")),
            row.getString("token_digest"),
            row.getBoolean("delivered"));
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final UpstreamAccounts accounts;
    private final RegistrationMailer mail;
    private final RegistrationMailCooldown cooldown;

    ExternalSignupEmail(
            JdbcTemplate jdbc, PlatformTransactionManager manager, UpstreamAccounts accounts, RegistrationMailer mail) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.accounts = accounts;
        this.mail = mail;
        this.cooldown = new RegistrationMailCooldown(jdbc);
    }

    Outcome start(UpstreamBrowserFlow.PendingSignup pending, String browserId, String username, String email) {
        if (!AccountFields.validUsername(username)) {
            return Outcome.INVALID_USERNAME;
        }
        String address = AccountFields.verifiedEmail(email);
        if (address == null) {
            return Outcome.INVALID_EMAIL;
        }
        String browser = AccountProof.digest(browserId);
        String previous =
                draft(pending.confirmationId(), browser).map(Draft::digest).orElse(null);
        return send(pending, browser, new Candidate(username, address), previous);
    }

    Outcome resend(UpstreamBrowserFlow.PendingSignup pending, String browserId) {
        String browser = AccountProof.digest(browserId);
        return draft(pending.confirmationId(), browser)
                .map(current -> send(pending, browser, current.candidate(), current.digest()))
                .orElse(Outcome.EXPIRED);
    }

    Optional<Delivery> delivery(String confirmation, String browserId) {
        return draft(confirmation, AccountProof.digest(browserId))
                .map(current -> new Delivery(current.candidate().email(), current.delivered()));
    }

    void discard(String confirmation, String browserId) {
        jdbc.update(
                "delete from jauth_external_signup_pending where confirmation_id = ? and browser_digest = ?",
                confirmation,
                AccountProof.digest(browserId));
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT5M")
    void purgeExpiredDrafts() {
        jdbc.update("delete from jauth_external_signup_pending where expires_at <= ?", now());
    }

    Optional<AccountDirectory.Account> verify(
            UpstreamBrowserFlow.PendingSignup pending, String browserId, String token) {
        if (!AccountProof.valid(token)) {
            return Optional.empty();
        }
        String proof = AccountProof.digest(token);
        String browser = AccountProof.digest(browserId);
        return transactions.execute(status -> {
            var draft = lockedProof(pending.confirmationId(), browser, proof);
            if (draft.isEmpty() || !now().isBefore(expiry(pending))) {
                return Optional.empty();
            }
            Candidate candidate = draft.get().candidate();
            var account = accounts.createVerified(
                    pending.identity(), candidate.username(), candidate.email(), pending.version());
            if (!now().isBefore(expiry(pending))) {
                status.setRollbackOnly();
                return Optional.empty();
            }
            jdbc.update(
                    "delete from jauth_external_signup_pending where confirmation_id = ? and token_digest = ?",
                    pending.confirmationId(),
                    proof);
            return Optional.of(account);
        });
    }

    private Outcome send(
            UpstreamBrowserFlow.PendingSignup pending, String browser, Candidate candidate, String previous) {
        if (accounts.signupStatus(pending.identity()) != UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED) {
            return Outcome.UNAVAILABLE;
        }
        if (!mail.available()) {
            return Outcome.MAIL_UNAVAILABLE;
        }
        String token = AccountProof.generate();
        String proof = AccountProof.digest(token);
        Draft draft = new Draft(candidate, proof, false);
        try {
            boolean staged =
                    Boolean.TRUE.equals(transactions.execute(status -> stage(pending, browser, draft, previous)));
            if (!staged) {
                return Outcome.EXPIRED;
            }
        } catch (DuplicateKeyException exception) {
            // The same address or browser draft already has a concurrent successful request.
            return Outcome.COOLDOWN;
        }
        // An unacknowledged email cannot create an account, even if its body reached a mailbox.
        if (!mail.sendExternalSignup(candidate.email(), token)) {
            return Outcome.MAIL_UNAVAILABLE;
        }
        int delivered = jdbc.update("""
                update jauth_external_signup_pending set delivered = true
                where confirmation_id = ? and token_digest = ? and expires_at > ?
                """, pending.confirmationId(), proof, now());
        return delivered == 1 ? Outcome.SENT : Outcome.EXPIRED;
    }

    private boolean stage(UpstreamBrowserFlow.PendingSignup pending, String browser, Draft draft, String previous) {
        OffsetDateTime now = now();
        OffsetDateTime expiresAt = expiry(pending);
        if (!now.isBefore(expiresAt)) {
            return false;
        }
        if (!writeDraft(pending.confirmationId(), browser, draft, previous, expiresAt)) {
            return false;
        }
        cooldown.reserve(draft.candidate().email(), now);
        return true;
    }

    private boolean writeDraft(
            String confirmation, String browser, Draft draft, String previous, OffsetDateTime expiresAt) {
        Candidate candidate = draft.candidate();
        if (previous == null) {
            jdbc.update("""
                    insert into jauth_external_signup_pending
                    (confirmation_id, browser_digest, username, email, token_digest, expires_at)
                    values (?, ?, ?, ?, ?, ?)
                    """, confirmation, browser, candidate.username(), candidate.email(), draft.digest(), expiresAt);
            return true;
        }
        return jdbc.update(
                        """
                update jauth_external_signup_pending
                set username = ?, email = ?, token_digest = ?, delivered = false
                where confirmation_id = ? and browser_digest = ? and token_digest = ?
                """, candidate.username(), candidate.email(), draft.digest(), confirmation, browser, previous)
                == 1;
    }

    private Optional<Draft> draft(String confirmation, String browser) {
        return jdbc.query("""
                        select username, email, token_digest, delivered from jauth_external_signup_pending
                        where confirmation_id = ? and browser_digest = ? and expires_at > ?
                        """, READ_DRAFT, confirmation, browser, now()).stream()
                .findFirst();
    }

    private Optional<Draft> lockedProof(String confirmation, String browser, String proof) {
        return jdbc.query("""
                        select username, email, token_digest, delivered from jauth_external_signup_pending
                        where confirmation_id = ? and browser_digest = ? and token_digest = ?
                        and delivered = true and expires_at > ? for update
                        """, READ_DRAFT, confirmation, browser, proof, now()).stream()
                .findFirst();
    }

    private static OffsetDateTime expiry(UpstreamBrowserFlow.PendingSignup pending) {
        return OffsetDateTime.ofInstant(pending.expiresAt(), ZoneOffset.UTC);
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    record Delivery(String email, boolean delivered) {}

    private record Candidate(String username, String email) {}

    private record Draft(Candidate candidate, String digest, boolean delivered) {}

    enum Outcome {
        /** SMTP accepted the message and the link can be redeemed in the originating browser. */
        SENT,
        /** The local username does not meet the naming policy. */
        INVALID_USERNAME,
        /** The destination mailbox syntax is invalid. */
        INVALID_EMAIL,
        /** The incoming signup or pending verification state is no longer current. */
        EXPIRED,
        /** The deployment does not permit this type of signup. */
        UNAVAILABLE,
        /** SMTP is unset or did not acknowledge the message. */
        MAIL_UNAVAILABLE,
        /** Another request has already reserved this email or draft slot. */
        COOLDOWN
    }
}
