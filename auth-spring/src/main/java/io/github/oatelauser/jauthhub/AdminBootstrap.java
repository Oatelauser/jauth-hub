package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Component
@Order(0)
final class AdminBootstrap implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final String accountFile;
    private final boolean verifiedEmailRequired;

    AdminBootstrap(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            @Value("${JAUTH_ADMIN_BOOTSTRAP_FILE:}") String accountFile,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.accountFile = accountFile;
        this.verifiedEmailRequired = "verified-email".equals(mailPolicy);
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (!StringUtils.hasText(accountFile)) {
            return;
        }
        try {
            transactions.executeWithoutResult(status -> initialize(Path.of(accountFile)));
        } catch (DuplicateKeyException exception) {
            throw new IllegalStateException("Administrator bootstrap requires an unused username and contact email");
        }
    }

    private void initialize(Path file) {
        // Lock the permanent marker first so a second starting instance cannot provision another administrator.
        String previousAccount = jdbc.queryForObject(
                "select account_id from jauth_admin_bootstrap where marker_id = 1 for update", String.class);
        if (previousAccount != null) {
            return;
        }
        Properties identity = readIdentity(file);
        String username = identity.getProperty("username", "");
        String hash = identity.getProperty("passwordHash", "");
        String suppliedEmail = identity.getProperty("verifiedEmail");
        String verifiedEmail = AccountFields.verifiedEmail(suppliedEmail);
        if (!AccountFields.validUsername(username) || !LocalAccountImport.validPasswordHash(hash)) {
            throw new IllegalStateException("Administrator bootstrap requires a username and a BCrypt password hash");
        }
        if (suppliedEmail != null && verifiedEmail == null) {
            throw new IllegalStateException("Administrator bootstrap contact email is invalid");
        }
        if (verifiedEmailRequired && verifiedEmail == null) {
            throw new IllegalStateException("Administrator bootstrap requires a deployment-verified contact email");
        }
        persistAdministrator(username, hash, verifiedEmail);
    }

    private void persistAdministrator(String username, String hash, String verifiedEmail) {
        String accountId = UUID.randomUUID().toString();
        jdbc.update("""
                insert into jauth_local_account (id, username, password_hash, enabled, verified_email, is_admin)
                values (?, ?, ?, true, ?, true)
                """, accountId, username, hash, verifiedEmail);
        jdbc.update("update jauth_admin_bootstrap set account_id = ? where marker_id = 1", accountId);
        jdbc.update(
                "insert into jauth_security_audit (event_id, event_type, target_account_id) values (?, ?, ?)",
                UUID.randomUUID().toString(),
                "admin.bootstrapped",
                accountId);
    }

    private static Properties readIdentity(Path file) {
        try {
            return LocalAccountImport.readFile(file);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the deployment administrator bootstrap file", exception);
        }
    }
}
