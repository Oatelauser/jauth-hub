package io.github.oatelauser.jauthhub;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
class AccountRecovery {

    private static final Duration CHALLENGE_LIFETIME = Duration.ofMinutes(15);
    private static final Duration MAIL_RETRY_DELAY = Duration.ofMinutes(1);
    private static final int ACCOUNT_ID_MAX_LENGTH = 36;
    private static final String ADMIN_ROLE = "ROLE_ADMIN";
    private static final String DELETE_CHALLENGE = "delete from jauth_password_reset where account_id = ?";
    private static final String LOCK_ACCOUNT = """
            select id, verified_email, password_hash, security_version, is_admin, host_password_managed
            from jauth_local_account
            where id = ? and enabled = true for update
            """;

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final AccountAccessRevocation revocation;
    private final SecurityAudit audit;
    private final HostAccountAuthority hostAccounts;
    private final boolean emailRequired;

    AccountRecovery(
            JdbcTemplate jdbc,
            PasswordEncoder passwords,
            AccountAccessRevocation revocation,
            SecurityAudit audit,
            HostAccountAuthority hostAccounts,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.revocation = revocation;
        this.audit = audit;
        this.hostAccounts = hostAccounts;
        this.emailRequired = AccountFields.requiresVerifiedEmail(mailPolicy);
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome changePassword(Authentication current, String currentPassword, String newPassword) {
        if (!AccountFields.validPassword(newPassword)) {
            return Outcome.INVALID_PASSWORD;
        }
        if (!localSession(current)) {
            return Outcome.STALE_SESSION;
        }
        LockedAccount account = lockAccount(current.getName());
        if (!matchesSession(current, account)) {
            return Outcome.STALE_SESSION;
        }
        if (account.hostManagedPassword()) {
            return Outcome.MANAGED_BY_HOST;
        }
        if (!account.hasPassword()
                || !AccountFields.matchesBcryptLength(currentPassword)
                || !passwords.matches(currentPassword, account.passwordHash())) {
            return Outcome.INVALID_CURRENT_PASSWORD;
        }
        changePasswordLocked(account.id(), passwords.encode(newPassword), account.id(), "account.password_changed");
        return Outcome.CHANGED;
    }

    @Transactional(rollbackFor = Exception.class)
    public Optional<ResetChallenge> requestByEmail(String email) {
        String address = AccountFields.verifiedEmail(email);
        if (!emailRequired || address == null) {
            return Optional.empty();
        }
        var accountId = jdbc
                .queryForList(
                        "select id from jauth_local_account where verified_email = ? and enabled = true",
                        String.class,
                        address)
                .stream()
                .findFirst();
        LockedAccount account = accountId.map(this::lockAccount).orElse(null);
        if (account == null || !account.hasPassword() || !address.equals(account.email())) {
            return Optional.empty();
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (requestedRecently(account, now)) {
            return Optional.empty();
        }
        var challenge = issueLocked(account, address, now);
        audit("account.password_reset_requested", null, account.id());
        return Optional.of(challenge);
    }

    @Transactional(rollbackFor = Exception.class)
    public Optional<ResetChallenge> issueIntranet(Authentication admin, String targetAccountId) {
        if (emailRequired) {
            return Optional.empty();
        }
        LockedAccount target = lockAdminAndTarget(admin, targetAccountId);
        if (target == null || !target.hasPassword()) {
            return Optional.empty();
        }
        var challenge = issueLocked(target, null, OffsetDateTime.now(ZoneOffset.UTC));
        audit("account.intranet_reset_issued", admin.getName(), target.id());
        return Optional.of(challenge);
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome consume(String token, String newPassword) {
        if (!AccountFields.validPassword(newPassword)) {
            return Outcome.INVALID_PASSWORD;
        }
        if (!AccountProof.valid(token)) {
            return Outcome.INVALID_CHALLENGE;
        }
        String digest = AccountProof.digest(token);
        var accountId = jdbc
                .queryForList(
                        "select account_id from jauth_password_reset where token_digest = ?", String.class, digest)
                .stream()
                .findFirst();
        LockedAccount account = accountId.map(this::lockAccount).orElse(null);
        if (account == null || !account.hasPassword() || !consumeLocked(account, digest)) {
            return Outcome.INVALID_CHALLENGE;
        }
        changePasswordLocked(account.id(), passwords.encode(newPassword), null, "account.password_reset");
        return Outcome.CHANGED;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean resetMfa(Authentication admin, String targetAccountId) {
        LockedAccount target = lockAdminAndTarget(admin, targetAccountId);
        if (target == null) {
            return false;
        }
        clearMfaLocked(target.id());
        revokeLocked(target.id());
        audit("account.mfa_reset", admin.getName(), target.id());
        return true;
    }

    void recoverAdministratorLocked(String accountId, String hash) {
        clearMfaLocked(accountId);
        changePasswordLocked(accountId, hash, null, "admin.emergency_recovered");
    }

    private boolean requestedRecently(LockedAccount account, OffsetDateTime now) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject("""
                select exists (select 1 from jauth_password_reset
                    where account_id = ? and security_version = ? and issued_at > ?)
                """, Boolean.class, account.id(), account.version(), now.minus(MAIL_RETRY_DELAY)));
    }

    private ResetChallenge issueLocked(LockedAccount account, String address, OffsetDateTime now) {
        String token = AccountProof.generate();
        jdbc.update(DELETE_CHALLENGE, account.id());
        jdbc.update(
                """
                insert into jauth_password_reset (account_id, token_digest, security_version, issued_at, expires_at)
                values (?, ?, ?, ?, ?)
                """, account.id(), AccountProof.digest(token), account.version(), now, now.plus(CHALLENGE_LIFETIME));
        return new ResetChallenge(token, address);
    }

    private boolean consumeLocked(LockedAccount account, String digest) {
        // The account lock precedes proof removal on both issuance and consumption across every node.
        return jdbc.update("""
                delete from jauth_password_reset
                where account_id = ? and token_digest = ? and security_version = ? and expires_at > ?
                """, account.id(), digest, account.version(), OffsetDateTime.now(ZoneOffset.UTC)) == 1;
    }

    private void changePasswordLocked(String accountId, String passwordHash, String actor, String event) {
        jdbc.update("update jauth_local_account set password_hash = ? where id = ?", passwordHash, accountId);
        revokeLocked(accountId);
        audit(event, actor, accountId);
    }

    private void clearMfaLocked(String accountId) {
        // Recovery codes cascade from the credential; reset also clears its attempt counter.
        jdbc.update("delete from jauth_mfa_credential where account_id = ?", accountId);
        jdbc.update("delete from jauth_mfa_attempt where account_id = ?", accountId);
    }

    private void revokeLocked(String accountId) {
        jdbc.update(DELETE_CHALLENGE, accountId);
        revocation.revokeLocked(accountId);
    }

    private LockedAccount lockAdminAndTarget(Authentication admin, String targetAccountId) {
        if (!localSession(admin)
                || !StringUtils.hasText(targetAccountId)
                || targetAccountId.length() > ACCOUNT_ID_MAX_LENGTH
                || admin.getAuthorities().stream().noneMatch(role -> ADMIN_ROLE.equals(role.getAuthority()))) {
            return null;
        }
        String actorId = admin.getName();
        // Crossed requests between two administrators take the same row order.
        boolean targetFirst = targetAccountId.compareTo(actorId) < 0;
        LockedAccount first = lockAccount(targetFirst ? targetAccountId : actorId);
        LockedAccount second =
                targetAccountId.equals(actorId) ? first : lockAccount(targetFirst ? actorId : targetAccountId);
        LockedAccount actor = targetFirst ? second : first;
        if (!matchesSession(admin, actor) || !actor.admin()) {
            return null;
        }
        return targetFirst ? first : second;
    }

    private LockedAccount lockAccount(String accountId) {
        if (!hostAccounts.permits(accountId)) {
            return null;
        }
        return jdbc
                .query(
                        LOCK_ACCOUNT,
                        (row, number) -> new LockedAccount(
                                row.getString("id"),
                                row.getString("verified_email"),
                                row.getString("password_hash"),
                                row.getLong("security_version"),
                                row.getBoolean("is_admin"),
                                row.getBoolean("host_password_managed")),
                        accountId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private static boolean localSession(Authentication current) {
        return current instanceof UsernamePasswordAuthenticationToken local && local.isAuthenticated();
    }

    private static boolean matchesSession(Authentication current, LockedAccount account) {
        return account != null && AccountSecurityVersion.matches(current.getDetails(), account.version());
    }

    private void audit(String event, String actor, String target) {
        audit.record(event, actor, target);
    }

    record ResetChallenge(String token, String email) {
        @Override
        public String toString() {
            return "ResetChallenge[redacted]";
        }
    }

    private record LockedAccount(
            String id, String email, String passwordHash, long version, boolean admin, boolean hostManagedPassword) {
        boolean hasPassword() {
            return passwordHash != null;
        }

        @Override
        public String toString() {
            return "LockedAccount[redacted]";
        }
    }

    enum Outcome {
        /** The credential change and revocation have committed. */
        CHANGED,
        /** The proposed password does not meet the account password rules. */
        INVALID_PASSWORD,
        /** The supplied password did not authenticate the existing local credential. */
        INVALID_CURRENT_PASSWORD,
        /** The host owns changes to this account's password. */
        MANAGED_BY_HOST,
        /** The reset proof is unavailable, expired, spent, or superseded. */
        INVALID_CHALLENGE,
        /** The account changed or the browser session is no longer current. */
        STALE_SESSION
    }
}
