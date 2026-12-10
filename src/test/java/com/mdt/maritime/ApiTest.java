package com.mdt.maritime;

import com.mdt.maritime.security.LoginAttempts;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.http.HttpClient;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.WebSocketHttpHeaders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Starts the real server against a real PostgreSQL and talks to it over HTTP, logged in like a browser. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
abstract class ApiTest {

    static final String PASSWORD = "test-only";

    record Res(int status, JsonNode body) {
    }

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    LoginAttempts attempts;

    private final JsonMapper json = JsonMapper.builder().build();
    private CookieManager cookies;
    private RestClient http;

    @BeforeEach
    void reset() {
        jdbc.execute("truncate satellite_image cascade");
        jdbc.execute("truncate ais_import cascade");
        jdbc.execute("truncate vessel_event cascade");
        jdbc.execute("truncate app_user");
        jdbc.execute("truncate spring_session cascade");
        attempts.clear();
        jdbc.update("insert into app_user (username, password_hash) values ('operator', ?)", "{noop}" + PASSWORD);
        newBrowser(true);
        assertThat(login(PASSWORD).status()).isEqualTo(204);
        assertThat(get("/auth/me").body().get("username").asString()).isEqualTo("operator");
    }

    /** Forgets all cookies, so the next request is not logged in. */
    void newBrowser(boolean sendCsrfToken) {
        cookies = new CookieManager();
        http = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port + "/api/v1")
                .requestFactory(new JdkClientHttpRequestFactory(HttpClient.newBuilder().cookieHandler(cookies).build()))
                .requestInterceptor((req, body, next) -> {
                    if (sendCsrfToken) {
                        cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
                                .findFirst().map(HttpCookie::getValue)
                                .ifPresent(token -> req.getHeaders().set("X-XSRF-TOKEN", token));
                    }
                    return next.execute(req, body);
                })
                .build();
    }

    Res login(String password) {
        return login("operator", password);
    }

    Res login(String username, String password) {
        get("/auth/me"); // hands out the CSRF cookie
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("username", username);
        form.add("password", password);
        return send(http.post().uri("/auth/login").contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form));
    }

    WebSocketHttpHeaders sessionHeaders() {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add("Cookie", cookies.getCookieStore().getCookies().stream()
                .map(c -> c.getName() + "=" + c.getValue()).collect(Collectors.joining("; ")));
        return headers;
    }

    private Res send(RestClient.RequestHeadersSpec<?> request) {
        return request.exchange((req, res) ->
                new Res(res.getStatusCode().value(), json.readTree(res.getBody().readAllBytes())));
    }

    byte[] download(String path) {
        return http.get().uri(path).retrieve().body(byte[].class);
    }

    Res get(String path) {
        return send(http.get().uri(path));
    }

    Res post(String path, Map<String, ?> body) {
        return send(http.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    Res delete(String path) {
        return send(http.delete().uri(path));
    }

    Res patch(String path, Map<String, ?> body) {
        return send(http.patch().uri(path).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    Res postForm(String path, MultiValueMap<String, Object> form) {
        return send(http.post().uri(path).contentType(MediaType.MULTIPART_FORM_DATA).body(form));
    }

    static ByteArrayResource file(String name) {
        return file(name, "not a real picture".getBytes());
    }

    static ByteArrayResource file(String name, byte[] content) {
        return new ByteArrayResource(content) {
            @Override
            public String getFilename() {
                return name;
            }
        };
    }

    static MultiValueMap<String, Object> uploadForm(ByteArrayResource file) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", file);
        form.add("sensor", "SAR");
        form.add("capturedAt", "2026-12-01T00:00:00Z");
        return form;
    }

    Res upload(String filename, String minLon, String maxLon) {
        MultiValueMap<String, Object> form = uploadForm(file(filename));
        form.add("minLon", minLon);
        form.add("minLat", "1.0");
        form.add("maxLon", maxLon);
        form.add("maxLat", "2.0");
        return postForm("/images", form);
    }

    String uploadedImageId() {
        Res res = upload("scene.tif", "103.0", "104.0");
        assertThat(res.status()).isEqualTo(201);
        return res.body().get("id").asString();
    }

    JsonNode waitForJob(Res started) {
        assertThat(started.status()).as("%s", started.body()).isEqualTo(202);
        String path = "/jobs/" + started.body().get("id").asString();
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode job = get(path).body();
            String status = job.get("status").asString();
            if (status.equals("SUCCEEDED") || status.equals("FAILED")) {
                return job;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Job did not finish in time");
    }

    JsonNode detectIn(String imageId) {
        JsonNode job = waitForJob(post("/jobs", Map.of("imageId", imageId)));
        assertThat(job.get("status").asString()).as("%s", job).isEqualTo("SUCCEEDED");
        return job;
    }
}
