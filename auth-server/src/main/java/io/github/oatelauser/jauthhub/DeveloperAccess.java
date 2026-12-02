package io.github.oatelauser.jauthhub;

import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class DeveloperAccess {

    private final JdbcTemplate jdbc;
    private final boolean openManagement;

    DeveloperAccess(JdbcTemplate jdbc, @Value("${jauth.developer.open-management:false}") boolean openManagement) {
        this.jdbc = jdbc;
        this.openManagement = openManagement;
    }

    boolean canManage(String actor) {
        return account(actor).filter(this::eligible).isPresent();
    }

    void requireManagement(String actor) {
        if (!canManage(actor)) {
            throw new ClientRegistryException(ClientRegistryException.Reason.FORBIDDEN);
        }
    }

    void requireAdministrator(String actor) {
        account(actor).filter(account -> account.enabled() && account.admin()).orElseThrow(DeveloperAccess::forbidden);
    }

    Account lockManager(String actor) {
        return lockedAccount(actor).filter(this::eligible).orElseThrow(DeveloperAccess::forbidden);
    }

    void lockAdministrator(String actor) {
        lockedAccount(actor)
                .filter(account -> account.enabled() && account.admin())
                .orElseThrow(DeveloperAccess::forbidden);
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean setDeveloper(String actor, String target, boolean enabled) {
        lockAdministrator(actor);
        return jdbc.update(
                        "update jauth_local_account set is_developer = ? where id = ? and deleted_at is null",
                        enabled,
                        target)
                > 0;
    }

    private boolean eligible(Account account) {
        return account.enabled() && (openManagement || account.admin() || account.developer());
    }

    private Optional<Account> account(String id) {
        return jdbc
                .query("""
                select enabled, is_admin, is_developer from jauth_local_account where id = ?
                """, (row, index) -> new Account(row.getBoolean(1), row.getBoolean(2), row.getBoolean(3)), id)
                .stream()
                .findFirst();
    }

    private Optional<Account> lockedAccount(String id) {
        return jdbc
                .query("""
                select enabled, is_admin, is_developer from jauth_local_account where id = ? for update
                """, (row, index) -> new Account(row.getBoolean(1), row.getBoolean(2), row.getBoolean(3)), id)
                .stream()
                .findFirst();
    }

    private static ClientRegistryException forbidden() {
        return new ClientRegistryException(ClientRegistryException.Reason.FORBIDDEN);
    }

    record Account(boolean enabled, boolean admin, boolean developer) {}
}
