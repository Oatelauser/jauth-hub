package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;

final class LocalAccountAuthenticationProvider extends DaoAuthenticationProvider {

    private static final int BCRYPT_MAX_BYTES = 72;

    LocalAccountAuthenticationProvider(LocalAccountServiceImpl localAccounts, PasswordEncoder encoder) {
        super(localAccounts);
        setPasswordEncoder(encoder);
    }

    @Override
    public Authentication authenticate(Authentication request) {
        Object credential = request.getCredentials();
        if (credential instanceof String password && exceedsBcryptLimit(password)) {
            throw new BadCredentialsException("Bad credentials");
        }
        return super.authenticate(request);
    }

    private static boolean exceedsBcryptLimit(String password) {
        return password.length() > BCRYPT_MAX_BYTES
                || password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES;
    }

    @Override
    protected Authentication createSuccessAuthentication(Object principal, Authentication request, UserDetails user) {
        var result = (AbstractAuthenticationToken) super.createSuccessAuthentication(principal, request, user);
        // Use ordinary wire types supported by the authorization JDBC security mapper.
        result.setDetails(new HashMap<>(
                Map.of(BrowserSessionLifetimeFilter.AUTH_TIME, Instant.now().toString())));
        return result;
    }
}
