package io.github.oatelauser.jauthhub;

import java.io.Serial;
import java.util.Collection;
import java.util.List;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
class LocalAccountServiceImpl implements UserDetailsService {

    private final AccountDirectory accounts;

    LocalAccountServiceImpl(AccountDirectory accounts) {
        this.accounts = accounts;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        return accounts.passwordCredential(username)
                .map(snapshot -> new Credential(
                        snapshot.accountId(), snapshot.passwordHash(), snapshot.enabled(), snapshot.version()))
                .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    static final class Credential implements UserDetails, CredentialsContainer {
        @Serial
        private static final long serialVersionUID = 1L;

        private static final List<GrantedAuthority> AUTHORITIES = List.of(new SimpleGrantedAuthority("ROLE_USER"));

        private final String accountId;
        private final boolean enabled;
        private final long version;
        private String passwordHash;

        Credential(String id, String hash, boolean enabled, long version) {
            this.accountId = id;
            this.passwordHash = hash;
            this.enabled = enabled;
            this.version = version;
        }

        long version() {
            return version;
        }

        @Override
        public Collection<? extends GrantedAuthority> getAuthorities() {
            return AUTHORITIES;
        }

        @Override
        public String getPassword() {
            return passwordHash;
        }

        @Override
        public String getUsername() {
            return accountId;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public void eraseCredentials() {
            passwordHash = null;
        }
    }
}
