package io.github.oatelauser.jauthhub;

import java.util.Optional;
import java.util.UUID;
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

    HostAccountProvisioning(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            HostAccountAuthority hostAccounts,
            PasswordEncoder passwords,
            SecurityAudit audit,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.hostAccounts = hostAccounts;
        this.passwords = passwords;
        this.audit = audit;
        this.emailRequired = AccountFields.requiresVerifiedEmail(mailPolicy);
    }

    String provision(UUID requestId, String hostAccountId, String username, String password, String verifiedEmail) {
        validateIdentity(requestId, hostAccountId, username);
        var existing = replay(requestId, hostAccountId, username);
        if (existing.isPresent()) {
            return existing.get();
        }
        String email = normalizeVerifiedEmail(verifiedEmail);
        if (!AccountFields.validPassword(password)) {
            throw new IllegalArgumentException("The initial password does not meet the JAuth password policy");
        }
        String passwordHash = passwords.encode(password);
        String subject = UUID.randomUUID().toString();
        try {
            transactions.executeWithoutResult(
                    status -> create(subject, requestId, hostAccountId, username, passwordHash, email));
            return subject;
        } catch (DuplicateKeyException conflict) {
            // PostgreSQL needs the failed transaction rolled back before reading a concurrent winner.
            return replay(requestId, hostAccountId, username)
                    .orElseThrow(
                            () -> new IllegalStateException("The host account, username, or email is already in use"));
        }
    }

    private static void validateIdentity(UUID requestId, String hostAccountId, String username) {
        if (requestId == null || !HostAccountAuthority.validHostAccountId(hostAccountId)) {
            throw new IllegalArgumentException("A provision request ID and a stable host account ID are required");
        }
        if (!AccountFields.validUsername(username)) {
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

    private Optional<String> replay(UUID requestId, String hostAccountId, String username) {
        return jdbc
                .query(
                        """
                        select a.id, a.username, h.host_account_id, a.deletion_started_at
                        from jauth_local_account a
                        left join jauth_host_account h on h.local_account_id = a.id
                        where a.host_provision_request_id = ?
                        """,
                        (row, index) -> new PreviousRequest(
                                row.getString("id"),
                                row.getString("username"),
                                row.getString("host_account_id"),
                                row.getObject("deletion_started_at") != null),
                        requestId)
                .stream()
                .findFirst()
                .map(previous -> previous.requireMatchingAccount(hostAccountId, username));
    }

    private void create(
            String subject, UUID requestId, String hostAccountId, String username, String passwordHash, String email) {
        jdbc.update("""
                insert into jauth_local_account (id, username, password_hash, enabled, verified_email,
                    host_provision_request_id)
                values (?, ?, ?, true, ?, ?)
                """, subject, username, passwordHash, email, requestId);
        hostAccounts.bindProvisioned(subject, hostAccountId);
        audit.record("account.host_provisioned", null, subject);
    }

    private record PreviousRequest(String subject, String username, String hostAccountId, boolean deleting) {
        String requireMatchingAccount(String requestedHostAccountId, String requestedUsername) {
            if (deleting || !requestedHostAccountId.equals(hostAccountId) || !requestedUsername.equals(username)) {
                throw new IllegalStateException(
                        "The provision request already belongs to a different or retired account");
            }
            return subject;
        }
    }
}
