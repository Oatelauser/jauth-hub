package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

class UpstreamAccounts {

    private static final int MAX_BCRYPT_BYTES = 72;
    private static final int MAX_EMAIL_LENGTH = 254;
    private static final String GOOGLE_PROVIDER_ID = "google";
    private static final String GOOGLE_ISSUER = "https://accounts.google.com";
    private static final String DOMAIN_HYPHEN = "-";
    private static final Pattern USERNAME = Pattern.compile("[a-zA-Z0-9_.-]{1,96}");
    private static final Pattern EMAIL_LOCAL_PART = Pattern.compile("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}");
    private static final Pattern EMAIL_DOMAIN_SEPARATOR = Pattern.compile("\\.");
    private static final Pattern EMAIL_DOMAIN_LABEL = Pattern.compile("[A-Za-z0-9-]{1,63}");
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final boolean externalSignupEnabled;
    private final boolean verifiedEmailRequired;
    private final boolean trustGoogleVerifiedEmail;

    UpstreamAccounts(
            JdbcTemplate jdbc,
            PasswordEncoder encoder,
            boolean externalSignupEnabled,
            boolean verifiedEmailRequired,
            boolean trustGoogleVerifiedEmail) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.externalSignupEnabled = externalSignupEnabled;
        this.verifiedEmailRequired = verifiedEmailRequired;
        this.trustGoogleVerifiedEmail = trustGoogleVerifiedEmail;
    }

    Optional<String> findLocalAccountId(UpstreamIdentity identity) {
        return jdbc
                .query(
                        """
                        select a.id, a.enabled
                        from jauth_upstream_identity i
                        join jauth_local_account a on a.id = i.local_account_id
                        where i.provider_id = ? and i.issuer = ? and i.subject = ?
                        """,
                        (row, index) -> new AccountState(row.getString("id"), row.getBoolean("enabled")),
                        identity.providerId(),
                        identity.issuer(),
                        identity.subject())
                .stream()
                .findFirst()
                .map(AccountState::enabledId);
    }

    boolean canConfirmWithPassword(String localAccountId) {
        return passwordHash(localAccountId).isPresent();
    }

    boolean passwordMatches(String localAccountId, String password) {
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > MAX_BCRYPT_BYTES) {
            return false;
        }
        return passwordHash(localAccountId)
                .map(hash -> encoder.matches(password, hash))
                .orElse(false);
    }

    Set<String> boundProviders(String localAccountId) {
        return Set.copyOf(jdbc.queryForList(
                "select provider_id from jauth_upstream_identity where local_account_id = ?",
                String.class,
                localAccountId));
    }

    SignupStatus signupStatus(UpstreamIdentity identity) {
        if (!externalSignupEnabled) {
            return SignupStatus.CLOSED;
        }
        if (verifiedEmailRequired && trustedVerifiedEmail(identity).isEmpty()) {
            return SignupStatus.VERIFIED_EMAIL_REQUIRED;
        }
        return SignupStatus.ALLOWED;
    }

    Optional<String> trustedVerifiedEmail(UpstreamIdentity identity) {
        if (!trustGoogleVerifiedEmail
                || !GOOGLE_PROVIDER_ID.equals(identity.providerId())
                || !GOOGLE_ISSUER.equals(identity.issuer())) {
            return Optional.empty();
        }
        String email = identity.verifiedEmail();
        if (!validEmail(email)) {
            return Optional.empty();
        }
        return Optional.of(email.toLowerCase(Locale.ROOT));
    }

    private static boolean validEmail(String email) {
        if (email == null || email.length() > MAX_EMAIL_LENGTH) {
            return false;
        }
        int separator = email.indexOf('@');
        if (separator < 1
                || !EMAIL_LOCAL_PART.matcher(email.substring(0, separator)).matches()) {
            return false;
        }
        String[] labels = EMAIL_DOMAIN_SEPARATOR.split(email.substring(separator + 1), -1);
        return labels.length > 1 && Arrays.stream(labels).allMatch(UpstreamAccounts::validDomainLabel);
    }

    private static boolean validDomainLabel(String label) {
        return EMAIL_DOMAIN_LABEL.matcher(label).matches()
                && !label.startsWith(DOMAIN_HYPHEN)
                && !label.endsWith(DOMAIN_HYPHEN);
    }

    @Transactional(rollbackFor = Exception.class)
    public void bind(String localAccountId, UpstreamIdentity identity) {
        if (!activeAccountLocked(localAccountId)) {
            throw new AccountException(Reason.ACCOUNT_DISABLED);
        }
        if (existingBindingForAccount(localAccountId, identity)) {
            return;
        }
        if (verifiedEmailBelongsToAnotherAccount(localAccountId, identity)) {
            throw new AccountException(Reason.CONFLICT);
        }
        insertIdentity(localAccountId, identity);
    }

    @Transactional(rollbackFor = Exception.class)
    public String create(UpstreamIdentity identity, String username) {
        enforceSignupPolicy(identity);
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new AccountException(Reason.INVALID_USERNAME);
        }
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update(
                    "insert into jauth_local_account (id, username, enabled, verified_email) values (?, ?, true, ?)",
                    id,
                    username,
                    trustedVerifiedEmail(identity).orElse(null));
        } catch (DuplicateKeyException ex) {
            throw new AccountException(Reason.CONFLICT);
        }
        insertIdentity(id, identity);
        return id;
    }

    private Optional<String> passwordHash(String localAccountId) {
        return jdbc.queryForList("""
                        select password_hash from jauth_local_account
                        where id = ? and enabled = true and password_hash is not null
                        """, String.class, localAccountId).stream().findFirst();
    }

    private boolean activeAccountLocked(String localAccountId) {
        return jdbc.queryForList(
                        "select enabled from jauth_local_account where id = ? for update",
                        Boolean.class,
                        localAccountId)
                .contains(Boolean.TRUE);
    }

    private boolean existingBindingForAccount(String localAccountId, UpstreamIdentity identity) {
        return !jdbc.queryForList(
                        """
                        select local_account_id from jauth_upstream_identity
                        where provider_id = ? and issuer = ? and subject = ? and local_account_id = ?
                        """, String.class, identity.providerId(), identity.issuer(), identity.subject(), localAccountId)
                .isEmpty();
    }

    private boolean verifiedEmailBelongsToAnotherAccount(String localAccountId, UpstreamIdentity identity) {
        return trustedVerifiedEmail(identity)
                .map(email -> jdbc.queryForObject(
                        "select exists (select 1 from jauth_local_account where verified_email = ? and id <> ?)",
                        Boolean.class,
                        email,
                        localAccountId))
                .orElse(false);
    }

    private void insertIdentity(String id, UpstreamIdentity identity) {
        try {
            jdbc.update("""
                    insert into jauth_upstream_identity (provider_id, issuer, subject, local_account_id)
                    values (?, ?, ?, ?)
                    """, identity.providerId(), identity.issuer(), identity.subject(), id);
        } catch (DuplicateKeyException ex) {
            // Either another account owns this identity or this account already uses this provider.
            throw new AccountException(Reason.CONFLICT);
        }
    }

    private void enforceSignupPolicy(UpstreamIdentity identity) {
        SignupStatus status = signupStatus(identity);
        if (status == SignupStatus.CLOSED) {
            throw new AccountException(Reason.SIGNUP_CLOSED);
        }
        if (status == SignupStatus.VERIFIED_EMAIL_REQUIRED) {
            throw new AccountException(Reason.VERIFIED_EMAIL_REQUIRED);
        }
    }

    enum SignupStatus {
        /** Signup is enabled and this identity satisfies the mail policy. */
        ALLOWED,
        /** Signup is disabled by deployment policy. */
        CLOSED,
        /** The deployment requires a trusted verified email. */
        VERIFIED_EMAIL_REQUIRED
    }

    enum Reason {
        /** The linked or requested local account is unavailable. */
        ACCOUNT_DISABLED,
        /** The identity, username or verified contact is already in use. */
        CONFLICT,
        /** The username does not conform to the local naming policy. */
        INVALID_USERNAME,
        /** External signup is closed for this deployment. */
        SIGNUP_CLOSED,
        /** No trusted verified email is available for this signup. */
        VERIFIED_EMAIL_REQUIRED
    }

    static final class AccountException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Reason reason;

        AccountException(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }

    private record AccountState(String id, boolean enabled) {
        String enabledId() {
            if (!enabled) {
                throw new AccountException(Reason.ACCOUNT_DISABLED);
            }
            return id;
        }
    }
}
