package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Component
@Order(-1)
final class AdminEmergencyRecovery implements ApplicationRunner {

    private static final Pattern RECOVERY_ID = Pattern.compile("[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AccountRecovery recovery;
    private final String accountFile;

    AdminEmergencyRecovery(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            AccountRecovery recovery,
            @Value("${JAUTH_ADMIN_RECOVERY_FILE:}") String accountFile) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.recovery = recovery;
        this.accountFile = accountFile;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (!StringUtils.hasText(accountFile)) {
            return;
        }
        try {
            var data = LocalAccountImport.readFile(Path.of(accountFile));
            String recoveryId = readRecoveryId(data.getProperty("recoveryId", ""));
            String username = data.getProperty("username", "");
            String hash = data.getProperty("passwordHash", "");
            if (!AccountFields.validUsername(username) || !LocalAccountImport.validPasswordHash(hash)) {
                throw new IllegalStateException(
                        "Administrator recovery requires a username and a BCrypt password hash");
            }
            transactions.executeWithoutResult(status -> recover(recoveryId, username, hash));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the deployment administrator recovery file", exception);
        }
    }

    private void recover(String recoveryId, String username, String hash) {
        // Every starting instance shares this lock, even if an operator changes the target in a repeated file.
        jdbc.queryForObject(
                "select marker_id from jauth_admin_bootstrap where marker_id = 1 for update", Integer.class);
        if (alreadyConsumed(recoveryId)) {
            return;
        }
        String target = jdbc.queryForList("""
                        select id from jauth_local_account
                        where username = ? and enabled = true and is_admin = true and host_password_managed = false
                        for update
                        """, String.class, username).stream()
                .findFirst()
                .orElseThrow(
                        () -> new IllegalStateException(
                                "Administrator recovery requires an enabled administrator eligible for local password recovery"));
        recovery.recoverAdministratorLocked(target, hash);
        jdbc.update("insert into jauth_admin_recovery_receipt (recovery_id) values (?)", recoveryId);
    }

    private boolean alreadyConsumed(String recoveryId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from jauth_admin_recovery_receipt where recovery_id = ?)",
                Boolean.class,
                recoveryId));
    }

    private static String readRecoveryId(String value) {
        if (!RECOVERY_ID.matcher(value).matches()) {
            throw new IllegalStateException("Administrator recovery requires a UUID recoveryId");
        }
        return value.toLowerCase(Locale.ROOT);
    }
}
