package io.github.oatelauser.jauthhub;

import java.util.OptionalLong;

/**
 * Verifies passwords using the embedding application's credential store.
 *
 * @author JAuth Hub contributors
 */
@FunctionalInterface
public interface HostAccountPasswordVerifier {

    /**
     * Verifies an active account and returns the security revision of the same committed
     * credential snapshot. Password changes must advance that revision atomically.
     * Apply the host's throttling and password policies, bound the operation, and avoid
     * retaining or logging the supplied password.
     *
     * @param hostAccountId the immutable, bound host account identifier
     * @param password the submitted password
     * @return the matching credential's revision, or empty if the proof fails
     * @throws RuntimeException if the credential store is unavailable
     */
    OptionalLong verify(String hostAccountId, String password);
}
