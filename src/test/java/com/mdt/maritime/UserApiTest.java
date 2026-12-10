package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;

/** Admins add and remove users; everyone changes their own password. */
class UserApiTest extends ApiTest {

    private static final String ADMIN_PASSWORD = "admin-test-password";

    @Value("${local.server.port}")
    int serverPort;

    @BeforeEach
    void addAdmin() {
        jdbc.update("insert into app_user (username, password_hash, role) values ('chief', ?, 'ADMIN')", "{noop}" + ADMIN_PASSWORD);
    }

    private void signInAsAdmin() {
        newBrowser(true);
        assertThat(login("chief", ADMIN_PASSWORD).status()).isEqualTo(204);
        assertThat(get("/auth/me").body().get("role").asString()).isEqualTo("ADMIN");
    }

    @Test
    void operatorsCannotManageUsers() {
        assertThat(get("/auth/me").body().get("role").asString()).isEqualTo("OPERATOR");
        assertThat(get("/users").status()).isEqualTo(403);
        assertThat(post("/users", Map.of("username", "kim", "role", "ADMIN")).status()).isEqualTo(403);
    }

    @Test
    void anAdminAddsAUserWhoSignsInWithTheGivenPassword() {
        signInAsAdmin();
        Res added = post("/users", Map.of("username", "kim", "role", "OPERATOR"));
        assertThat(added.status()).as("%s", added.body()).isEqualTo(201);
        String password = added.body().get("password").asString();
        assertThat(password).hasSize(22);
        assertThat(get("/users").body().findValuesAsString("username")).containsExactly("chief", "kim", "operator");

        assertThat(post("/users", Map.of("username", "kim", "role", "OPERATOR")).status()).isEqualTo(409);
        assertThat(post("/users", Map.of("username", "Kim Lee", "role", "OPERATOR")).status()).isEqualTo(400);
        assertThat(delete("/users/chief").status()).isEqualTo(400);

        newBrowser(true);
        assertThat(login("kim", password).status()).isEqualTo(204);
        assertThat(get("/auth/me").body().get("role").asString()).isEqualTo("OPERATOR");
    }

    @Test
    void removingAUserSignsThemOutAtOnce() throws Exception {
        signInAsAdmin();
        String password = post("/users", Map.of("username", "kim", "role", "OPERATOR")).body().get("password").asString();
        newBrowser(true);
        assertThat(login("kim", password).status()).isEqualTo(204);
        String kimsCookies = sessionHeaders().getFirst("Cookie");
        assertThat(meWith(kimsCookies)).isEqualTo(200);

        signInAsAdmin();
        assertThat(delete("/users/kim").status()).isEqualTo(204);
        assertThat(meWith(kimsCookies)).isEqualTo(401);
        newBrowser(true);
        assertThat(login("kim", password).status()).isEqualTo(401);
    }

    @Test
    void aResetPasswordReplacesTheOldOneAndSignsOut() throws Exception {
        signInAsAdmin();
        String first = post("/users", Map.of("username", "kim", "role", "OPERATOR")).body().get("password").asString();
        newBrowser(true);
        assertThat(login("kim", first).status()).isEqualTo(204);
        String kimsCookies = sessionHeaders().getFirst("Cookie");

        signInAsAdmin();
        JsonNode reset = post("/users/kim/password", Map.of()).body();
        assertThat(meWith(kimsCookies)).isEqualTo(401);
        newBrowser(true);
        assertThat(login("kim", first).status()).isEqualTo(401);
        assertThat(login("kim", reset.get("password").asString()).status()).isEqualTo(204);
    }

    @Test
    void sessionsAreKeptInTheDatabaseAndRemovedWithTheUser() throws Exception {
        assertThat(sessionsOf("operator")).isEqualTo(1);
        signInAsAdmin();
        String password = post("/users", Map.of("username", "kim", "role", "OPERATOR")).body().get("password").asString();
        newBrowser(true);
        assertThat(login("kim", password).status()).isEqualTo(204);
        assertThat(sessionsOf("kim")).isEqualTo(1);
        signInAsAdmin();
        assertThat(delete("/users/kim").status()).isEqualTo(204);
        assertThat(sessionsOf("kim")).isZero();
    }

    @Test
    void changingYourPasswordSignsOutYourOtherSessions() throws Exception {
        String elsewhere = sessionHeaders().getFirst("Cookie");
        newBrowser(true);
        assertThat(login(PASSWORD).status()).isEqualTo(204);
        assertThat(sessionsOf("operator")).isEqualTo(2);
        assertThat(post("/auth/password", Map.of("currentPassword", PASSWORD, "newPassword", "a-long-new-password")).status()).isEqualTo(204);
        assertThat(get("/auth/me").status()).as("this session").isEqualTo(200);
        assertThat(meWith(elsewhere)).as("the other session").isEqualTo(401);
        assertThat(sessionsOf("operator")).isEqualTo(1);
    }

    private int sessionsOf(String username) {
        return jdbc.queryForObject("select count(*) from spring_session where principal_name = ?", Integer.class, username);
    }

    @Test
    void everyoneChangesTheirOwnPassword() {
        assertThat(post("/auth/password", Map.of("currentPassword", "wrong", "newPassword", "a-long-new-password")).status()).isEqualTo(400);
        assertThat(post("/auth/password", Map.of("currentPassword", PASSWORD, "newPassword", "short")).status()).isEqualTo(400);
        assertThat(post("/auth/password", Map.of("currentPassword", PASSWORD, "newPassword", "operator-123456")).status()).isEqualTo(400);
        assertThat(post("/auth/password", Map.of("currentPassword", PASSWORD, "newPassword", "a-long-new-password")).status()).isEqualTo(204);
        newBrowser(true);
        assertThat(login(PASSWORD).status()).isEqualTo(401);
        assertThat(login("a-long-new-password").status()).isEqualTo(204);
    }

    private int meWith(String cookies) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serverPort + "/api/v1/auth/me"))
                .header("Cookie", cookies).GET().build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
