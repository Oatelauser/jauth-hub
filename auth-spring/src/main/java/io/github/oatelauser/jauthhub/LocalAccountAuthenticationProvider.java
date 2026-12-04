package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;

final class LocalAccountAuthenticationProvider extends DaoAuthenticationProvider {

    private static final int BCRYPT_MAX_BYTES = 72;
    private static final String BAD_CREDENTIALS = "Bad credentials";
    private final HostAccountPasswordProof hostPasswords;

    LocalAccountAuthenticationProvider(
            LocalAccountServiceImpl localAccounts, PasswordEncoder encoder, HostAccountPasswordProof hostPasswords) {
        super(localAccounts);
        setPasswordEncoder(encoder);
        this.hostPasswords = hostPasswords;
    }

    @Override
    public Authentication authenticate(Authentication request) {
        Object credential = request.getCredentials();
        var subject = hostPasswords.managedSubject(request.getName());
        if (subject.isPresent()) {
            return authenticateHost(request, subject.get(), credential);
        }
        if (credential instanceof String password && exceedsBcryptLimit(password)) {
            throw new BadCredentialsException(BAD_CREDENTIALS);
        }
        return super.authenticate(request);
    }

    private Authentication authenticateHost(Authentication request, String subject, Object credential) {
        if (!(credential instanceof String password)) {
            throw new BadCredentialsException(BAD_CREDENTIALS);
        }
        var account =
                hostPasswords.verify(subject, password).orElseThrow(() -> new BadCredentialsException(BAD_CREDENTIALS));
        var principal = new LocalAccountServiceImpl.Credential(account.id(), null, true, account.version());
        var authentication =
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities());
        authentication.setDetails(request.getDetails());
        return authentication;
    }

    private static boolean exceedsBcryptLimit(String password) {
        return password.length() > BCRYPT_MAX_BYTES
                || password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES;
    }
}
