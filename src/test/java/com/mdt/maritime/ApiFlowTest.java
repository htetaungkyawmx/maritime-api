package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.image.GeoTiffFile;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;

class ApiFlowTest extends ApiTest {

    private static final Map<String, Object> DRIFT = Map.of("hours", 24, "windSpeedMps", 8, "windFromDeg", 270,
            "currentSpeedMps", 0.4, "currentTowardDeg", 90);

    @Test
    void fromUploadToReport() {
        String imageId = uploadedImageId();
        JsonNode job = detectIn(imageId);
        assertThat(job.get("processingMs").asLong()).isPositive();

        JsonNode found = get("/detections?jobId=" + job.get("id").asString()).body();
        assertThat(found.get("type").asString()).isEqualTo("FeatureCollection");
        assertThat(found.get("features").size()).isEqualTo(3);
        for (JsonNode f : found.get("features")) {
            assertThat(f.get("geometry").get("coordinates").get(0).asDouble()).isBetween(103.0, 104.0);
            assertThat(f.get("geometry").get("coordinates").get(1).asDouble()).isBetween(1.0, 2.0);
            assertThat(f.get("properties").get("explanation").get("summary").asString()).isNotBlank();
            assertThat(f.get("properties").get("model").asString()).startsWith("mock");
        }

        JsonNode raft = found.get("features").get(0);
        assertThat(raft.get("properties").get("label").asString()).isEqualTo("life_raft");
        String raftId = raft.get("id").asString();

        Res drift = post("/detections/" + raftId + "/drift", DRIFT);
        assertThat(drift.status()).as("%s", drift.body()).isEqualTo(201);
        assertThat(drift.body().get("path").size()).isEqualTo(25);
        assertThat(drift.body().get("path").get(24).get("time").asString()).isEqualTo("2026-12-02T00:00:00Z");
        assertThat(drift.body().get("explanation").get("factors").size()).isPositive();
        assertThat(get("/detections/" + raftId + "/drift").body().size()).isEqualTo(1);

        JsonNode alerts = get("/alerts?unacknowledged=true").body();
        // Several alerts can be raised in the same instant, so find the raft's rather than relying on order.
        JsonNode raftAlert = null;
        for (JsonNode alert : alerts) {
            raftAlert = alert.get("label").asString().equals("life_raft") ? alert : raftAlert;
        }
        assertThat(raftAlert).as("%s", alerts).isNotNull();
        assertThat(raftAlert.get("severity").asString()).isEqualTo("HIGH");
        int open = alerts.size();
        Res ack = post("/alerts/" + raftAlert.get("id").asString() + "/ack", Map.of());
        assertThat(ack.body().get("acknowledgedBy").asString()).isEqualTo("operator");
        assertThat(get("/alerts?unacknowledged=true").body().size()).isEqualTo(open - 1);

        JsonNode report = get("/reports/" + imageId).body();
        assertThat(report.get("containsMockData").asBoolean()).isTrue();
        assertThat(report.get("detections").get("features").size()).isEqualTo(3);
        assertThat(report.get("drift").size()).isEqualTo(1);
        assertThat(report.get("alerts").size()).isEqualTo(open);
    }

    @Test
    void operatorReviewFeedsFalseAlarmRate() {
        String imageId = uploadedImageId();
        detectIn(imageId);
        JsonNode features = get("/detections?imageId=" + imageId).body().get("features");
        assertThat(get("/metrics").body().get("bySensor").get(0).get("falseAlarmRate").isNull()).isTrue();

        Res confirmed = patch("/detections/" + features.get(0).get("id").asString(),
                Map.of("status", "CONFIRMED"));
        assertThat(confirmed.body().get("properties").get("reviewedBy").asString()).isEqualTo("operator");
        assertThat(confirmed.body().get("properties").get("status").asString()).isEqualTo("CONFIRMED");
        patch("/detections/" + features.get(1).get("id").asString(),
                Map.of("status", "REJECTED", "note", "just a wave"));

        JsonNode sar = get("/metrics").body().get("bySensor").get(0);
        assertThat(sar.get("sensor").asString()).isEqualTo("SAR");
        assertThat(sar.get("falseAlarmRate").asDouble()).isEqualTo(0.5);
        assertThat(get("/detections?status=REJECTED").body().get("features").size()).isEqualTo(1);
    }

    @Test
    void radiusFilterIncludesAndExcludesByRealDistance() {
        detectIn(uploadedImageId());
        JsonNode features = get("/detections").body().get("features");
        JsonNode a = features.get(0).get("geometry").get("coordinates");
        JsonNode b = features.get(1).get("geometry").get("coordinates");
        double km = jdbc.queryForObject("select distance_km(?, ?, ?, ?)", Double.class,
                a.get(1).asDouble(), a.get(0).asDouble(), b.get(1).asDouble(), b.get(0).asDouble());
        String other = features.get(1).get("id").asString();
        String near = "/detections?lat=" + a.get(1).asDouble() + "&lon=" + a.get(0).asDouble() + "&radiusKm=";

        assertThat(get(near + (km + 0.1)).body().get("features").toString()).contains(other);
        assertThat(get(near + Math.max(0.01, km - 0.1)).body().get("features").toString()).doesNotContain(other);
        assertThat(get("/detections?bbox=-10,-10,0,0").body().get("features").size()).isZero();
        assertThat(jdbc.queryForObject("select distance_km(0, 0, 0, 1)", Double.class))
                .isBetween(111.1, 111.3);
    }

    @Test
    void searchByTextAndByReferenceImage() {
        String imageId = uploadedImageId();
        MultiValueMap<String, Object> byText = new LinkedMultiValueMap<>();
        byText.add("imageId", imageId);
        byText.add("text", "Red container");
        waitForJob(postForm("/searches", byText));
        assertThat(get("/detections?label=red_container").body().get("features").size()).isEqualTo(1);

        MultiValueMap<String, Object> byImage = new LinkedMultiValueMap<>();
        byImage.add("imageId", imageId);
        byImage.add("references", file("a.png"));
        byImage.add("references", file("b.png"));
        JsonNode job = waitForJob(postForm("/searches", byImage));
        assertThat(job.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(get("/detections?label=reference_match").body().toString()).contains("2 reference image(s)");

        MultiValueMap<String, Object> empty = new LinkedMultiValueMap<>();
        empty.add("imageId", imageId);
        assertThat(postForm("/searches", empty).status()).isEqualTo(400);
    }

    @Test
    void dashboardReceivesAlertOverWebSocket() throws Exception {
        BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        WebSocketSession session = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession s, TextMessage message) {
                messages.add(message.getPayload());
            }
        }, sessionHeaders(), URI.create("ws://127.0.0.1:" + port + "/ws/alerts")).get(5, TimeUnit.SECONDS);
        try {
            detectIn(uploadedImageId());
            assertThat(messages.poll(5, TimeUnit.SECONDS)).contains("life_raft").contains("HIGH");
        } finally {
            session.close();
        }
    }

    @Test
    void geoTiffNeedsNoTypedLocationAndHasAPreview() {
        byte[] tiff = GeoTiffFile.create(100, 50, 103.5, 1.5, 0.01, 0);
        Res res = postForm("/images", uploadForm(file("scene.tif", tiff)));
        assertThat(res.status()).as("%s", res.body()).isEqualTo(201);
        assertThat(res.body().get("bbox").get(0).asDouble()).isEqualTo(103.5);

        byte[] png = download("/images/" + res.body().get("id").asString() + "/preview");
        assertThat(png).startsWith(0x89, 'P', 'N', 'G');

        Res plain = postForm("/images", uploadForm(file("photo.png")));
        assertThat(plain.status()).isEqualTo(400);
        assertThat(plain.body().get("detail").asString()).contains("does not contain its location");
        assertThat(get("/images/" + uploadedImageId() + "/preview").status()).isEqualTo(404);
    }

    @Test
    void badInputIsRejectedClearly() {
        assertThat(upload("malware.exe", "103.0", "104.0").status()).isEqualTo(415);
        assertThat(upload("scene.tif", "104.0", "103.0").status()).isEqualTo(400);
        assertThat(upload("scene.tif", "NaN", "104.0").status()).isEqualTo(400);

        UUID missing = UUID.randomUUID();
        assertThat(post("/jobs", Map.of("imageId", missing)).status()).isEqualTo(404);
        assertThat(post("/jobs", Map.of()).body().get("detail").asString()).contains("imageId");
        assertThat(get("/jobs/" + missing).status()).isEqualTo(404);
        assertThat(get("/jobs/not-a-uuid").status()).isEqualTo(400);
        assertThat(get("/reports/" + missing).status()).isEqualTo(404);
        assertThat(post("/detections/" + missing + "/drift", DRIFT).status()).isEqualTo(404);
        assertThat(get("/detections?bbox=1,2,3").status()).isEqualTo(400);
        assertThat(get("/detections?lat=1").status()).isEqualTo(400);
        assertThat(get("/detections?status=MAYBE").status()).isEqualTo(400);
        assertThat(get("/detections?limit=0").status()).isEqualTo(400);

        Res notFound = get("/images/" + missing);
        assertThat(notFound.status()).isEqualTo(404);
        assertThat(notFound.body().get("detail").asString()).contains(missing.toString());
    }
}
