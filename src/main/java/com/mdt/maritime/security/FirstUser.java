package com.mdt.maritime.security;

import com.mdt.maritime.config.MaritimeProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * On a brand-new database, creates one user with a random password. The password goes to a private file
 * rather than the log, and there is no built-in default that someone could guess.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class FirstUser implements ApplicationRunner {

    private static final String USERNAME = "root";

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final MaritimeProperties props;

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (jdbc.sql("select count(*) from app_user").query(Long.class).single() > 0) {
            return;
        }
        byte[] random = new byte[12];
        new SecureRandom().nextBytes(random);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);

        Path file = props.firstLoginFile().toAbsolutePath().normalize();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "username: " + USERNAME + "\npassword: " + password + "\n");
        file.toFile().setReadable(false, false);
        file.toFile().setReadable(true, true);

        jdbc.sql("insert into app_user (username, password_hash) values (?, ?)")
                .params(USERNAME, encoder.encode(password)).update();
        log.warn("Created the first user. Its password is in {}", file);
    }
}
