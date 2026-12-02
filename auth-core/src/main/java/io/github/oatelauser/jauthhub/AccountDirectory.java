package io.github.oatelauser.jauthhub;

import java.util.Optional;

/**
 * Reads current local identity and credential state from its authoritative store.
 *
 * @author JAuth Hub contributors
 */
public interface AccountDirectory {

    /**
     * Reads the current account state for a session or authentication interaction.
     *
     * @param id stable local account identifier
     * @return the current snapshot, or empty if the account is disabled or missing
     */
    Optional<Account> activeAccount(String id);

    /**
     * Reads the password credential and security version as one snapshot.
     *
     * @param username the local login name
     * @return the password credential, or empty when the account has no local password
     */
    Optional<PasswordCredential> passwordCredential(String username);

    record Account(String id, String username, boolean admin, long version) {}

    record PasswordCredential(String accountId, String passwordHash, boolean enabled, long version) {
        @Override
        public String toString() {
            return "PasswordCredential[accountId=" + accountId + ", enabled=" + enabled + ", version=" + version + "]";
        }
    }
}
