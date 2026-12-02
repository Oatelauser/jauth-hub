package io.github.oatelauser.jauthhub;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Component
final class AccountRecoveryMail {

    private static final Logger LOG = LoggerFactory.getLogger(AccountRecoveryMail.class);
    private static final int MAX_WORKERS = 2;
    private static final int QUEUE_CAPACITY = 16;
    private final AccountRecovery recovery;
    private final RegistrationMailer mail;
    private final boolean emailMode;
    private final ThreadPoolTaskExecutor dispatch = new ThreadPoolTaskExecutor();

    AccountRecoveryMail(
            AccountRecovery recovery,
            RegistrationMailer mail,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy) {
        this.recovery = recovery;
        this.mail = mail;
        this.emailMode = AccountFields.requiresVerifiedEmail(mailPolicy);
        dispatch.setCorePoolSize(1);
        dispatch.setMaxPoolSize(MAX_WORKERS);
        dispatch.setQueueCapacity(QUEUE_CAPACITY);
        dispatch.setThreadNamePrefix("jauth-recovery-mail-");
        dispatch.initialize();
    }

    boolean isEmailMode() {
        return emailMode;
    }

    boolean available() {
        return !emailMode || mail.available();
    }

    void request(String email) {
        if (AccountFields.verifiedEmail(email) == null) {
            return;
        }
        try {
            // Account lookup and SMTP both run off the response path to keep acknowledgement uniform.
            dispatch.execute(() -> send(email));
        } catch (TaskRejectedException ex) {
            LOG.debug("Password recovery mail queue is full or shutting down");
        }
    }

    private void send(String email) {
        try {
            recovery.requestByEmail(email).ifPresent(challenge -> {
                if (!mail.sendPasswordRecovery(challenge.email(), challenge.token())) {
                    LOG.warn("Password recovery mail could not be delivered by the configured sender");
                }
            });
        } catch (DataAccessException ex) {
            // Driver messages can contain request data. Surface only the failure class in the log.
            LOG.warn("Password recovery request failed: {}", ex.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() {
        dispatch.destroy();
    }
}
