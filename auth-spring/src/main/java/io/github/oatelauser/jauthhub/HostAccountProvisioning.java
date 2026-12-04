package io.github.oatelauser.jauthhub;

import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Provisions a JAuth account and its host binding as a single administrative operation.
 *
 * @author JAuth Hub contributors
 */
@Component
final class HostAccountProvisioning {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final HostAccountAuthority hostAccounts;
    private final PasswordEncoder passwords;
    private final SecurityAudit audit;
    private final boolean emailRequired;
    private final boolean hostPasswordsConfigured;

    HostAccountProvisioning(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            HostAccountAuthority hostAccounts,
            PasswordEncoder passwords,
            SecurityAudit audit,
            ObjectProvider<HostAccountPasswordVerifier> hostPasswords,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.hostAccounts = hostAccounts;
        this.passwords = passwords;
        this.audit = audit;
        this.emailRequired = AccountFields.requiresVerifiedEmail(mailPolicy);
        this.hostPasswordsConfigured = hostPasswords.getIfAvailable() != null;
    }

    String provision(UUID requestId, String hostAccountId, String username, String password, String verifiedEmail) {
        return provision(new Request(requestId, hostAccountId, username, false), password, verifiedEmail);
    }

    String provisionUsingHostPassword(UUID requestId, String hostAccountId, String username, String verifiedEmail) {
        if (!hostPasswordsConfigured) {
            throw new IllegalStateException("No host password verifier is configured");
        }
        return provision(new Request(requestId, hostAccountId, username, true), null, verifiedEmail);
    }

    private String provision(Request request, String password, String verifiedEmail) {
        validateIdentity(request);
        var existing = replay(request);
        if (existing.isPresent()) {
            return existing.get();
        }
        String email = normalizeVerifiedEmail(verifiedEmail);
        String passwordHash = request.hostManagedPassword() ? null : encodeInitialPassword(password);
        String subject = UUID.randomUUID().toString();
        try {
            transactions.executeWithoutResult(status -> create(subject, request, passwordHash, email));
            return subject;
        } catch (DuplicateKeyException conflict) {
            // PostgreSQL needs the failed transaction rolled back before reading a concurrent winner.
            return replay(request)
                    .orElseThrow(
                            () -> new IllegalStateException("The host account, username, or email is already in use"));
        }
    }

    private String encodeInitialPassword(String password) {
        if (!AccountFields.validPassword(password)) {
            throw new IllegalArgumentException("The initial password does not meet the JAuth password policy");
        }
        return passwords.encode(password);
    }

    private static void validateIdentity(Request request) {
        if (request.id() == null || !HostAccountAuthority.validHostAccountId(request.hostAccountId())) {
            throw new IllegalArgumentException("A provision request ID and a stable host account ID are required");
        }
        if (!AccountFields.validUsername(request.username())) {
            throw new IllegalArgumentException("The JAuth username is invalid");
        }
    }

    private String normalizeVerifiedEmail(String verifiedEmail) {
        String email = AccountFields.verifiedEmail(verifiedEmail);
        boolean needsValidEmail = emailRequired || verifiedEmail != null;
        if (email == null && needsValidEmail) {
            throw new IllegalArgumentException("A valid host-verified contact email is required");
        }
        return email;
    }

    private Optional<String> replay(Request request) {
        return jdbc
                .query(
                        """
                        select a.id, a.username, h.host_account_id, a.deletion_started_at, a.host_password_managed
                        from jauth_local_account a
                        left join jauth_host_account h on h.local_account_id = a.id
                        where a.host_provision_request_id = ?
                        """,
                        (row, index) -> new PreviousRequest(
                                row.getString("id"),
                                row.getString("username"),
                                row.getString("host_account_id"),
                                row.getObject("deletion_started_at") != null,
                                row.getBoolean("host_password_managed")),
                        request.id())
                .stream()
                .findFirst()
                .map(previous -> previous.requireMatchingAccount(request));
    }

    private void create(String subject, Request request, String passwordHash, String email) {
        jdbc.update("""
                insert into jauth_local_account (id, username, password_hash, enabled, verified_email,
                    host_provision_request_id, host_password_managed)
                values (?, ?, ?, true, ?, ?, ?)
                """, subject, request.username(), passwordHash, email, request.id(), request.hostManagedPassword());
        hostAccounts.bindProvisioned(subject, request.hostAccountId());
        audit.record("account.host_provisioned", null, subject);
    }

    private record Request(UUID id, String hostAccountId, String username, boolean hostManagedPassword) {}

    private record PreviousRequest(
            String subject, String username, String hostAccountId, boolean deleting, boolean hostManagedPassword) {
        String requireMatchingAccount(Request request) {
            boolean sameIdentity = request.hostAccountId().equals(hostAccountId)
                    && request.username().equals(username);
            if (deleting || !sameIdentity || request.hostManagedPassword() != hostManagedPassword) {
                throw new IllegalStateException(
                        "The provision request already belongs to a different or retired account");
            }
            return subject;
        }
    }
}
