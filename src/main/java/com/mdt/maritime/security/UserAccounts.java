package com.mdt.maritime.security;

import com.mdt.maritime.common.Errors;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The people who may sign in. Admins add and remove them; new users and reset passwords get a random password that is
 * shown once, so no one picks a weak one or a default. Removing a user or resetting their password signs them out.
 */
@Service
@RequiredArgsConstructor
class UserAccounts {

    enum Role { ADMIN, OPERATOR }

    static final String NAME_PATTERN = "[a-z0-9][a-z0-9._-]{2,39}";
    static final int MIN_PASSWORD = 12;
    static final int MAX_PASSWORD = 200;

    record Account(String username, Role role, Instant createdAt) {
    }

    /** {@code password} is shown once and never stored as it is. */
    record NewPassword(String username, Role role, String password) {
    }

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final SessionRegistry sessions;

    /** 16 random bytes: 22 letters, digits, - and _. */
    static String randomPassword() {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    List<Account> all() {
        return jdbc.sql("select username, role, created_at from app_user order by username")
                .query((rs, n) -> new Account(rs.getString(1), Role.valueOf(rs.getString(2)), rs.getTimestamp(3).toInstant()))
                .list();
    }

    Role role(String username) {
        return jdbc.sql("select role from app_user where username = ?").param(username).query(String.class).optional()
                .map(Role::valueOf).orElseThrow(() -> Errors.notFound("User", username));
    }

    @Transactional
    NewPassword add(String username, Role role) {
        if (username == null || !username.matches(NAME_PATTERN)) {
            throw Errors.badRequest("username must be 3 to 40 small letters, digits, dots, dashes or underscores, "
                    + "starting with a letter or digit");
        }
        if (jdbc.sql("select count(*) from app_user where username = ?").param(username).query(Long.class).single() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "There is already a user " + username);
        }
        String password = randomPassword();
        jdbc.sql("insert into app_user (username, password_hash, role) values (?, ?, ?)")
                .params(username, encoder.encode(password), role.name()).update();
        return new NewPassword(username, role, password);
    }

    @Transactional
    NewPassword resetPassword(String username, String by) {
        if (username.equals(by)) {
            throw Errors.badRequest("Change your own password with POST /auth/password");
        }
        Role role = role(username);
        String password = randomPassword();
        jdbc.sql("update app_user set password_hash = ? where username = ?").params(encoder.encode(password), username).update();
        signOut(username);
        return new NewPassword(username, role, password);
    }

    @Transactional
    void remove(String username, String by) {
        if (username.equals(by)) {
            throw Errors.badRequest("You cannot remove yourself: ask another admin");
        }
        if (jdbc.sql("delete from app_user where username = ?").param(username).update() == 0) {
            throw Errors.notFound("User", username);
        }
        signOut(username);
    }

    /** @return false if the current password is wrong */
    @Transactional
    boolean changeOwnPassword(String username, String current, String next) {
        String hash = jdbc.sql("select password_hash from app_user where username = ?").param(username)
                .query(String.class).optional().orElseThrow(() -> Errors.notFound("User", username));
        if (current == null || !encoder.matches(current, hash)) {
            return false;
        }
        if (next == null || next.length() < MIN_PASSWORD || next.length() > MAX_PASSWORD) {
            throw Errors.badRequest("The new password must be %d to %d characters".formatted(MIN_PASSWORD, MAX_PASSWORD));
        }
        if (next.equals(current)) {
            throw Errors.badRequest("The new password must differ from the current one");
        }
        if (next.toLowerCase(java.util.Locale.ROOT).contains(username.toLowerCase(java.util.Locale.ROOT))) {
            throw Errors.badRequest("The new password must not contain the username");
        }
        jdbc.sql("update app_user set password_hash = ? where username = ?").params(encoder.encode(next), username).update();
        return true;
    }

    private void signOut(String username) {
        for (Object principal : sessions.getAllPrincipals()) {
            if (principal instanceof UserDetails u && u.getUsername().equals(username)) {
                sessions.getAllSessions(principal, false).forEach(SessionInformation::expireNow);
            }
        }
    }
}
