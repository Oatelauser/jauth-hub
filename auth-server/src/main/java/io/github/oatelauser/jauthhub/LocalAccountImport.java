package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
class LocalAccountImport implements ApplicationRunner {

    private static final Pattern USERNAME = Pattern.compile("[a-zA-Z0-9_.-]{1,96}");
    private static final Pattern PASSWORD_HASH = Pattern.compile("\\$2[aby]\\$1[0-6]\\$[./A-Za-z0-9]{53}");
    private static final int MAX_FILE_BYTES = 4096;

    private final JdbcTemplate jdbc;
    private final String accountFile;

    LocalAccountImport(
            JdbcTemplate jdbc, @Value("${JAUTH_LOCAL_ACCOUNT_FILE:${jauth.local-account-file:}}") String accountFile) {
        this.jdbc = jdbc;
        this.accountFile = accountFile;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (!StringUtils.hasText(accountFile)) {
            return;
        }
        Properties data = readFile(Path.of(accountFile));
        String username = data.getProperty("username", "");
        String hash = data.getProperty("passwordHash", "");
        if (!USERNAME.matcher(username).matches()
                || !PASSWORD_HASH.matcher(hash).matches()) {
            throw new IllegalStateException("Local account import requires a username and a BCrypt password hash");
        }
        try {
            jdbc.update(
                    "insert into jauth_local_account (id, username, password_hash, enabled) values (?, ?, ?, true)",
                    UUID.randomUUID().toString(),
                    username,
                    hash);
        } catch (DuplicateKeyException ex) {
            // Reusing the initialization file must never change existing credentials or re-enable an account.
            Integer existing = jdbc.queryForObject(
                    "select count(*) from jauth_local_account where username = ?", Integer.class, username);
            if (!Integer.valueOf(1).equals(existing)) {
                throw ex;
            }
        }
    }

    private static Properties readFile(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES) {
            throw new IllegalStateException("Local account import requires a regular file of at most 4096 bytes");
        }
        Properties data = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            data.load(reader);
        }
        return data;
    }
}
