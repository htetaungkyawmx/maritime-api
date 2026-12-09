package com.mdt.maritime.security;

import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Login and logout themselves are handled by {@link SecurityConfig}. */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    record Me(String username) {
    }

    @GetMapping("/me")
    Me me(Principal user) {
        return new Me(user.getName());
    }
}
