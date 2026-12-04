package io.github.oatelauser.jauthhub;

import java.io.Serial;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

@Service
class MfaCredentials {

    private static final int RECOVERY_CODE_COUNT = 10;
    private static final int ATTEMPT_LIMIT = 10;
    private static final int ATTEMPT_WINDOW_SECONDS = 300;
    private static final String ENROLLMENT_PURPOSE = "enrollment-v1";
    private static final String STORED_PURPOSE = "configured-v1";
    private static final String AUTHENTICATOR_ISSUER = "JAuth Hub";
    private static final Pattern RECOVERY_CODE = Pattern.compile("[A-Za-z0-9_-]{22}");

    private final JdbcTemplate jdbc;
    private final MfaSecrets secrets;
    private final HostAccountAuthority hostAccounts;
    private final Clock clock;

    @Autowired
    MfaCredentials(JdbcTemplate jdbc, MfaSecrets secrets, HostAccountAuthority hostAccounts) {
        this(jdbc, secrets, hostAccounts, Clock.systemUTC());
    }

    MfaCredentials(JdbcTemplate jdbc, MfaSecrets secrets, HostAccountAuthority hostAccounts, Clock clock) {
        this.jdbc = jdbc;
        this.secrets = secrets;
        this.hostAccounts = hostAccounts;
        this.clock = clock;
    }

    boolean enrolled(String accountId) {
        return !jdbc.queryForList(
                        "select account_id from jauth_mfa_credential where account_id = ?", String.class, accountId)
                .isEmpty();
    }

    Enrollment newEnrollment(String accountId, String username) {
        byte[] seed = secrets.newTotpSecret();
        try {
            String enrollmentKey = secrets.seal(ENROLLMENT_PURPOSE, accountId, seed);
            String secret = TotpCodes.authenticatorSecret(seed);
            return new Enrollment(secret, authenticatorUri(username, secret), enrollmentKey);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public List<String> enroll(String accountId, long securityVersion, String enrollmentKey, String totp) {
        if (!lockCurrentAccount(accountId, securityVersion) || enrolled(accountId)) {
            return List.of();
        }
        Instant now = clock.instant();
        countAttempt(accountId, now);
        byte[] seed = secrets.open(ENROLLMENT_PURPOSE, accountId, enrollmentKey);
        try {
            var step = TotpCodes.matchingStep(seed, totp, now);
            if (step.isEmpty()) {
                return List.of();
            }
            jdbc.update(
                    "insert into jauth_mfa_credential (account_id, encrypted_secret, last_accepted_step) values (?, ?, ?)",
                    accountId,
                    secrets.seal(STORED_PURPOSE, accountId, seed),
                    step.getAsLong());
            return createRecoveryCodes(accountId);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean verify(String accountId, long securityVersion, String code, boolean recovery) {
        if (!lockCurrentAccount(accountId, securityVersion)) {
            return false;
        }
        Instant now = clock.instant();
        countAttempt(accountId, now);
        return recovery ? verifyRecoveryCode(accountId, code) : verifyTotp(accountId, code, now);
    }

    private boolean verifyTotp(String accountId, String code, Instant now) {
        Optional<String> stored = jdbc
                .queryForList(
                        "select encrypted_secret from jauth_mfa_credential where account_id = ?",
                        String.class,
                        accountId)
                .stream()
                .findFirst();
        if (stored.isEmpty()) {
            return false;
        }
        byte[] seed = secrets.open(STORED_PURPOSE, accountId, stored.get());
        try {
            var matched = TotpCodes.matchingStep(seed, code, now);
            if (matched.isEmpty()) {
                return false;
            }
            long step = matched.getAsLong();
            return jdbc.update("""
                    update jauth_mfa_credential set last_accepted_step = ?
                    where account_id = ? and last_accepted_step < ?
                    """, step, accountId, step) == 1;
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    private boolean verifyRecoveryCode(String accountId, String code) {
        if (code == null || !RECOVERY_CODE.matcher(code).matches()) {
            return false;
        }
        return jdbc.update(
                        "delete from jauth_mfa_recovery_code where account_id = ? and code_digest = ?",
                        accountId,
                        secrets.recoveryDigest(accountId, code))
                == 1;
    }

    private List<String> createRecoveryCodes(String accountId) {
        var codes = new ArrayList<String>(RECOVERY_CODE_COUNT);
        for (int index = 0; index < RECOVERY_CODE_COUNT; index++) {
            String code = secrets.newRecoveryCode();
            jdbc.update(
                    "insert into jauth_mfa_recovery_code (account_id, code_digest) values (?, ?)",
                    accountId,
                    secrets.recoveryDigest(accountId, code));
            codes.add(code);
        }
        return List.copyOf(codes);
    }

    private boolean lockCurrentAccount(String accountId, long securityVersion) {
        // The account lock makes an in-flight enrollment or challenge respect an administrator's reset.
        return hostAccounts.permits(accountId)
                && jdbc.queryForList("""
                        select security_version from jauth_local_account
                        where id = ? and enabled = true for update
                        """, Long.class, accountId).contains(securityVersion);
    }

    private void countAttempt(String accountId, Instant now) {
        long currentWindow = Math.floorDiv(now.getEpochSecond(), ATTEMPT_WINDOW_SECONDS);
        var saved = jdbc
                .query(
                        "select window_number, attempt_count from jauth_mfa_attempt where account_id = ?",
                        (row, index) -> new AttemptWindow(row.getLong("window_number"), row.getInt("attempt_count")),
                        accountId)
                .stream()
                .findFirst();
        if (saved.isEmpty()) {
            jdbc.update(
                    "insert into jauth_mfa_attempt (account_id, window_number, attempt_count) values (?, ?, 1)",
                    accountId,
                    currentWindow);
            return;
        }
        AttemptWindow window = saved.get();
        if (currentWindow > window.number()) {
            jdbc.update(
                    "update jauth_mfa_attempt set window_number = ?, attempt_count = 1 where account_id = ?",
                    currentWindow,
                    accountId);
            return;
        }
        if (window.count() >= ATTEMPT_LIMIT) {
            throw new RateLimitedException();
        }
        jdbc.update("update jauth_mfa_attempt set attempt_count = attempt_count + 1 where account_id = ?", accountId);
    }

    private static String authenticatorUri(String username, String secret) {
        return UriComponentsBuilder.newInstance()
                .scheme("otpauth")
                .host("totp")
                .pathSegment(AUTHENTICATOR_ISSUER + ":" + username)
                .queryParam("secret", secret)
                .queryParam("issuer", AUTHENTICATOR_ISSUER)
                .queryParam("algorithm", "SHA1")
                .queryParam("digits", TotpCodes.DIGITS)
                .queryParam("period", TotpCodes.STEP_SECONDS)
                .build()
                .encode()
                .toUriString();
    }

    record Enrollment(String secret, String uri, String enrollmentKey) {
        @Override
        public String toString() {
            return "Enrollment[redacted]";
        }
    }

    private record AttemptWindow(long number, int count) {}

    static final class RateLimitedException extends IllegalStateException {
        @Serial
        private static final long serialVersionUID = 1L;

        RateLimitedException() {
            super("MFA attempt limit reached");
        }
    }
}
