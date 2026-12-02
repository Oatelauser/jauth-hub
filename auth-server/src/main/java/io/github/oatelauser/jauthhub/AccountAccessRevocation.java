package io.github.oatelauser.jauthhub;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class AccountAccessRevocation {

    private final JdbcTemplate jdbc;

    AccountAccessRevocation(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The caller locks the account in the same transaction to serialize revocation with grant writes. */
    void revokeLocked(String accountId) {
        jdbc.update("update jauth_local_account set security_version = security_version + 1 where id = ?", accountId);
        jdbc.update("delete from oauth2_authorization where principal_name = ?", accountId);
    }
}
