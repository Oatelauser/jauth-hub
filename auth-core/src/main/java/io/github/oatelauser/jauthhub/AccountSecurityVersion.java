package io.github.oatelauser.jauthhub;

import java.util.Map;

final class AccountSecurityVersion {

    /** Shared by persisted browser sessions and authorization principals. */
    static final String KEY = "securityVersion";

    private AccountSecurityVersion() {}

    static boolean matches(Object details, long version) {
        return details instanceof Map<?, ?> values && Long.toString(version).equals(values.get(KEY));
    }

    static long read(Object details) {
        if (details instanceof Map<?, ?> values && values.get(KEY) instanceof String value) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ex) {
                return -1;
            }
        }
        return -1;
    }
}
