package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LoginTest extends ApiTest {

    @Test
    void nothingIsReadableWithoutLogin() {
        newBrowser(true);
        for (String path : List.of("/images", "/detections", "/alerts", "/metrics", "/auth/me")) {
            assertThat(get(path).status()).as(path).isEqualTo(401);
        }
    }

    @Test
    void wrongPasswordIsRefused() {
        newBrowser(true);
        assertThat(login("wrong").status()).isEqualTo(401);
        assertThat(get("/auth/me").status()).isEqualTo(401);
    }

    @Test
    void fiveWrongPasswordsLockTheNameEvenForTheRightOne() {
        newBrowser(true);
        for (int i = 0; i < 5; i++) {
            assertThat(login("wrong").status()).isEqualTo(401);
        }
        Res locked = login(PASSWORD);
        assertThat(locked.status()).isEqualTo(429);
        assertThat(locked.body().get("detail").asString()).startsWith("Too many wrong passwords. Try again in 15 minutes");
        assertThat(get("/auth/me").status()).isEqualTo(401);
        // a name that does not exist is locked the same way, so a refusal does not tell which names exist
        for (int i = 0; i < 5; i++) {
            assertThat(login("nobody", "wrong").status()).isEqualTo(401);
        }
        assertThat(login("nobody", "wrong").status()).isEqualTo(429);
    }

    @Test
    void logoutEndsTheSession() {
        assertThat(post("/auth/logout", Map.of()).status()).isEqualTo(204);
        assertThat(get("/auth/me").status()).isEqualTo(401);
    }

    @Test
    void writesNeedTheCsrfToken() {
        newBrowser(false);
        assertThat(login(PASSWORD).status()).isEqualTo(403);
    }
}
