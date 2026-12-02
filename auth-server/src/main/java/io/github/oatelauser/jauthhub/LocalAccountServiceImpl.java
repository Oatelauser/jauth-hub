package io.github.oatelauser.jauthhub;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
class LocalAccountServiceImpl implements UserDetailsService {

    private final JdbcTemplate jdbc;

    LocalAccountServiceImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        List<UserDetails> accounts = jdbc.query(
                """
                select id, password_hash, enabled
                from jauth_local_account
                where username = ? and password_hash is not null
                """,
                (row, index) -> User.withUsername(row.getString("id"))
                        .password(row.getString("password_hash"))
                        .disabled(!row.getBoolean("enabled"))
                        .roles("USER")
                        .build(),
                username);
        return accounts.stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }
}
