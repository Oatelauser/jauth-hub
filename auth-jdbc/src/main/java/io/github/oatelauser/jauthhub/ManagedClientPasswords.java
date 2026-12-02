package io.github.oatelauser.jauthhub;

import java.util.List;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

final class ManagedClientPasswords implements PasswordEncoder {

    private static final String PREFIX = "{jauth-rotation}";
    private static final String DELIMITER = ":";
    private final PasswordEncoder delegate = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    static String encodeActiveHashes(List<String> hashes) {
        if (hashes.size() == 1) {
            return hashes.getFirst();
        }
        return PREFIX + String.join(DELIMITER, hashes);
    }

    @Override
    public String encode(CharSequence rawPassword) {
        return delegate.encode(rawPassword);
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        if (encodedPassword == null || !encodedPassword.startsWith(PREFIX)) {
            return delegate.matches(rawPassword, encodedPassword);
        }
        boolean matches = false;
        for (String candidate : encodedPassword.substring(PREFIX.length()).split(DELIMITER)) {
            matches |= delegate.matches(rawPassword, candidate);
        }
        return matches;
    }
}
