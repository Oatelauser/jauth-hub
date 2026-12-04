package io.github.oatelauser.jauthhub;

import static io.github.oatelauser.jauthhub.SignupPolicy.Kind.EXTERNAL;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

class UpstreamAccounts {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final SignupPolicy signupPolicy;
    private final HostAccountAuthority hostAccounts;
    private final HostAccountPasswordProof hostPasswords;
    private final boolean verifiedEmailRequired;
    private final Predicate<UpstreamIdentity> emailTrust;

    UpstreamAccounts(
            JdbcTemplate jdbc,
            PasswordEncoder encoder,
            SignupPolicy signupPolicy,
            HostAccountAuthority hostAccounts,
            HostAccountPasswordProof hostPasswords,
            boolean verifiedEmailRequired,
            Predicate<UpstreamIdentity> emailTrust) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.signupPolicy = signupPolicy;
        this.hostAccounts = hostAccounts;
        this.hostPasswords = hostPasswords;
        this.verifiedEmailRequired = verifiedEmailRequired;
        this.emailTrust = emailTrust;
    }

    Optional<AccountDirectory.Account> findLocalAccount(UpstreamIdentity identity) {
        return jdbc
                .queryForList("""
                        select local_account_id from jauth_upstream_identity
                        where provider_id = ? and issuer = ? and subject = ?
                        """, String.class, identity.providerId(), identity.issuer(), identity.subject())
                .stream()
                .findFirst()
                .map(id -> activeBinding(identity, id));
    }

    private AccountDirectory.Account activeBinding(UpstreamIdentity identity, String accountId) {
        if (!hostAccounts.permits(accountId)) {
            throw new AccountException(Reason.ACCOUNT_DISABLED);
        }
        // Recheck the binding with the reconciled version so an unlinked identity cannot use a fresh version.
        return jdbc
                .query(
                        """
                        select a.username, a.is_admin, a.security_version
                        from jauth_upstream_identity i
                        join jauth_local_account a on a.id = i.local_account_id
                        where i.provider_id = ? and i.issuer = ? and i.subject = ?
                            and a.id = ? and a.enabled = true
                        """,
                        (row, index) -> new AccountDirectory.Account(
                                accountId,
                                row.getString("username"),
                                row.getBoolean("is_admin"),
                                row.getLong("security_version")),
                        identity.providerId(),
                        identity.issuer(),
                        identity.subject(),
                        accountId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new AccountException(Reason.ACCOUNT_DISABLED));
    }

    boolean canConfirmWithPassword(String localAccountId) {
        // Losing access to the host does not remove the requirement to verify ownership.
        return hostManagedPassword(localAccountId) || hasLocalPassword(localAccountId);
    }

    boolean hasLocalPassword(String localAccountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from jauth_local_account
                    where id = ? and enabled = true and password_hash is not null
                )
                """, Boolean.class, localAccountId));
    }

    boolean hostManagedPassword(String localAccountId) {
        return hostPasswords.managed(localAccountId);
    }

    boolean passwordMatches(String localAccountId, String password) {
        if (hostManagedPassword(localAccountId)) {
            return hostPasswords.verify(localAccountId, password).isPresent();
        }
        if (!AccountFields.matchesBcryptLength(password)) {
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
        if (!signupPolicy.enabled(EXTERNAL)) {
            return SignupStatus.CLOSED;
        }
        if (needsLocalEmailProof(identity)) {
            return SignupStatus.VERIFIED_EMAIL_REQUIRED;
        }
        return SignupStatus.ALLOWED;
    }

    Optional<String> trustedVerifiedEmail(UpstreamIdentity identity) {
        if (!emailTrust.test(identity)) {
            return Optional.empty();
        }
        return Optional.ofNullable(AccountFields.verifiedEmail(identity.verifiedEmail()));
    }

    @Transactional(rollbackFor = Exception.class)
    public void bind(String localAccountId, UpstreamIdentity identity, long providerVersion, long accountVersion) {
        if (!activeAccountLocked(localAccountId, accountVersion)) {
            throw new AccountException(Reason.ACCOUNT_DISABLED);
        }
        requireProviderLocked(identity, providerVersion);
        if (existingBindingForAccount(localAccountId, identity)) {
            return;
        }
        if (verifiedEmailBelongsToAnotherAccount(localAccountId, identity)) {
            throw new AccountException(Reason.CONFLICT);
        }
        insertIdentity(localAccountId, identity);
    }

    @Transactional(rollbackFor = Exception.class)
    public AccountDirectory.Account create(UpstreamIdentity identity, String username, long providerVersion) {
        requireProviderLocked(identity, providerVersion);
        requireSignupOpen();
        if (needsLocalEmailProof(identity)) {
            throw new AccountException(Reason.VERIFIED_EMAIL_REQUIRED);
        }
        return insertAccountAndIdentity(
                identity, username, trustedVerifiedEmail(identity).orElse(null));
    }

    @Transactional(rollbackFor = Exception.class)
    public AccountDirectory.Account createVerified(
            UpstreamIdentity identity, String username, String verifiedEmail, long providerVersion) {
        requireProviderLocked(identity, providerVersion);
        requireSignupOpen();
        if (!needsLocalEmailProof(identity)) {
            throw new AccountException(Reason.VERIFIED_EMAIL_REQUIRED);
        }
        String address = AccountFields.verifiedEmail(verifiedEmail);
        if (address == null) {
            throw new AccountException(Reason.VERIFIED_EMAIL_REQUIRED);
        }
        return insertAccountAndIdentity(identity, username, address);
    }

    private AccountDirectory.Account insertAccountAndIdentity(
            UpstreamIdentity identity, String username, String email) {
        if (!AccountFields.validUsername(username)) {
            throw new AccountException(Reason.INVALID_USERNAME);
        }
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update(
                    "insert into jauth_local_account (id, username, enabled, verified_email) values (?, ?, true, ?)",
                    id,
                    username,
                    email);
        } catch (DuplicateKeyException ex) {
            throw new AccountException(Reason.CONFLICT);
        }
        insertIdentity(id, identity);
        return new AccountDirectory.Account(id, username, false, 0);
    }

    private void requireProviderLocked(UpstreamIdentity identity, long version) {
        // Version zero identifies deployment configuration, which is immutable for this process.
        if (version == 0) {
            return;
        }
        var current = jdbc.queryForList("""
                select configuration_version from jauth_upstream_provider
                where provider_id = ? and issuer = ? and enabled = true for update
                """, Long.class, identity.providerId(), identity.issuer());
        if (!current.contains(version)) {
            throw new AccountException(Reason.PROVIDER_CHANGED);
        }
    }

    private Optional<String> passwordHash(String localAccountId) {
        if (!hostAccounts.permits(localAccountId)) {
            return Optional.empty();
        }
        return jdbc.queryForList("""
                        select password_hash from jauth_local_account
                        where id = ? and enabled = true and password_hash is not null
                        """, String.class, localAccountId).stream().findFirst();
    }

    private boolean activeAccountLocked(String localAccountId, long accountVersion) {
        return hostAccounts.permits(localAccountId)
                && jdbc.queryForList("""
                        select security_version from jauth_local_account
                        where id = ? and enabled = true for update
                        """, Long.class, localAccountId).contains(accountVersion);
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

    private void requireSignupOpen() {
        if (!signupPolicy.lockEnabled(EXTERNAL)) {
            throw new AccountException(Reason.SIGNUP_CLOSED);
        }
    }

    private boolean needsLocalEmailProof(UpstreamIdentity identity) {
        return verifiedEmailRequired && trustedVerifiedEmail(identity).isEmpty();
    }

    enum SignupStatus {
        /** Signup is enabled and this identity satisfies the mail policy. */
        ALLOWED,
        /** Signup is closed by the current local policy. */
        CLOSED,
        /** The user must prove ownership of an email address to create an account. */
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
        /** The provider was disabled or changed after the upstream proof was created. */
        PROVIDER_CHANGED,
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
}
