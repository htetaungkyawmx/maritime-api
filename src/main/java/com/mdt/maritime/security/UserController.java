package com.mdt.maritime.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For admins only (see {@link SecurityConfig}). */
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
class UserController {

    private final UserAccounts users;

    record NewUser(String username, @NotNull UserAccounts.Role role) {
    }

    @GetMapping
    List<UserAccounts.Account> list() {
        return users.all();
    }

    /** The answer holds the new user's password, shown this once. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    UserAccounts.NewPassword add(@Valid @RequestBody NewUser body) {
        return users.add(body.username(), body.role());
    }

    /** Signs the user out; the answer holds the new password, shown this once. */
    @PostMapping("/{username}/password")
    UserAccounts.NewPassword resetPassword(@PathVariable String username, Principal admin) {
        return users.resetPassword(username, admin.getName());
    }

    /** Signs the user out. */
    @DeleteMapping("/{username}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable String username, Principal admin) {
        users.remove(username, admin.getName());
    }
}
