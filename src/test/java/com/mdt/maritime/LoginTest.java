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
