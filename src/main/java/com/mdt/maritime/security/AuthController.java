package com.mdt.maritime.security;

import com.mdt.maritime.common.Errors;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Login and logout themselves are handled by {@link SecurityConfig}. */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
class AuthController {

    private final UserAccounts users;
    private final LoginAttempts attempts;

    record Me(String username, UserAccounts.Role role) {
    }

    record PasswordChange(String currentPassword, String newPassword) {
    }

    @GetMapping("/me")
    Me me(Principal user) {
        return new Me(user.getName(), users.role(user.getName()));
    }

    /** A wrong current password counts as a wrong sign-in. Signs out the user's other sessions. */
    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@RequestBody PasswordChange body, Principal user, HttpServletRequest request) {
        Duration wait = attempts.waitFor(user.getName(), request.getRemoteAddr());
        if (!wait.isZero() && !wait.isNegative()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong passwords. Try again later.");
        }
        String thisSession = request.getSession(false) == null ? null : request.getSession(false).getId();
        if (!users.changeOwnPassword(user.getName(), body.currentPassword(), body.newPassword(), thisSession)) {
            attempts.failed(user.getName(), request.getRemoteAddr());
            throw Errors.badRequest("The current password is wrong");
        }
    }
}
