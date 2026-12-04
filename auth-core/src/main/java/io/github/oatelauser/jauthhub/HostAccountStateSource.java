package io.github.oatelauser.jauthhub;

import java.util.Optional;

/**
 * Reads committed security state for an account managed by the embedding application.
 *
 * @author JAuth Hub contributors
 */
@FunctionalInterface
public interface HostAccountStateSource {

    /**
     * Looks up an immutable host account identifier on the authoritative store.
     * Implementations must use a bounded, uncached read. Return empty for a missing
     * account and throw on an unavailable store.
     *
     * @param hostAccountId the identifier registered by the host
     * @return the account's latest committed state
     */
    Optional<State> lookup(String hostAccountId);

    /**
     * The revision must advance whenever the host enables, disables, or revokes access
     * for the account. An older revision must never be reused, including after a restore.
     *
     * @param enabled whether the host permits use of the account
     * @param revision the nonnegative security revision
     */
    record State(boolean enabled, long revision) {
        public State {
            if (revision < 0) {
                throw new IllegalArgumentException("Host account revision must be nonnegative");
            }
        }
    }
}
