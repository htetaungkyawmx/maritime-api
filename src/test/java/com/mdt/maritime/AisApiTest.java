package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

class AisApiTest extends ApiTest {

    /** Two ships just outside the uploaded picture's corners, at the time it was taken: AIS reaches it, but no ship is in it. */
    private static final String FAR_SHIPS = """
            MMSI,BaseDateTime,LAT,LON,SOG,COG,VesselName,VesselType
            563000001,2026-12-01T00:00:00,0.9,102.9,10,90,FAR WEST,70
            563000002,2026-12-01T00:00:00,2.1,104.1,0,0,FAR EAST,80
            """;

    private Res loadAis(String filename, String csv) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", file(filename, csv.getBytes(StandardCharsets.UTF_8)));
        return postForm("/ais", form);
    }

    /** A picture with one vessel in it, at a random place. */
    private JsonNode vessel(String imageId) {
        MultiValueMap<String, Object> search = new LinkedMultiValueMap<>();
        search.add("imageId", imageId);
        search.add("text", "vessel");
        waitForJob(postForm("/searches", search));
        return get("/detections?imageId=" + imageId).body().get("features").get(0);
    }

    private List<JsonNode> darkAlerts() {
        List<JsonNode> dark = new ArrayList<>();
        get("/alerts").body().forEach(a -> {
            if (a.get("kind").asString().equals("DARK_VESSEL")) {
                dark.add(a);
            }
        });
        return dark;
    }

    @Test
    void aVesselNoAisShipExplainsIsDarkOnceAisArrives() {
        String imageId = uploadedImageId();
        JsonNode vessel = vessel(imageId);
        JsonNode before = get("/images/" + imageId + "/ais").body();
        assertThat(before.get("covered").asBoolean()).isFalse();
        assertThat(before.get("vessels").get(0).get("verdict").asString()).isEqualTo("NO_AIS_DATA");
        assertThat(darkAlerts()).isEmpty();

        Res loaded = loadAis("strait.csv", FAR_SHIPS);
        assertThat(loaded.status()).as("%s", loaded.body()).isEqualTo(201);
        assertThat(loaded.body().get("positions").asInt()).isEqualTo(2);
        assertThat(loaded.body().get("ships").asInt()).isEqualTo(2);
        assertThat(loaded.body().get("duplicates").asInt()).isZero();

        JsonNode after = get("/images/" + imageId + "/ais").body();
        assertThat(after.get("covered").asBoolean()).isTrue();
        assertThat(after.get("coverage").asString()).contains("strait.csv");
        JsonNode check = after.get("vessels").get(0);
        assertThat(check.get("detectionId").asString()).isEqualTo(vessel.get("id").asString());
        assertThat(check.get("verdict").asString()).isEqualTo("DARK");
        assertThat(check.get("explanation").asString()).contains("No AIS ship was close enough");
        assertThat(darkAlerts()).singleElement().satisfies(a -> {
            assertThat(a.get("detectionId").asString()).isEqualTo(vessel.get("id").asString());
            assertThat(a.get("severity").asString()).isEqualTo("MEDIUM");
            assertThat(a.get("message").asString()).startsWith("Vessel with no AIS signal");
        });

        Res again = loadAis("strait.csv", FAR_SHIPS);
        assertThat(again.body().get("positions").asInt()).isZero();
        assertThat(again.body().get("duplicates").asInt()).isEqualTo(2);
        assertThat(darkAlerts()).as("one alert per vessel").hasSize(1);
    }

    @Test
    void anAisShipAtTheVesselMatchesIt() {
        String imageId = uploadedImageId();
        JsonNode vessel = vessel(imageId);
        double lon = vessel.get("geometry").get("coordinates").get(0).asDouble();
        double lat = vessel.get("geometry").get("coordinates").get(1).asDouble();
        loadAis("here.csv", FAR_SHIPS + String.format(Locale.ROOT, "563000003,2026-12-01T00:00:00,%.6f,%.6f,0,0,RIGHT HERE,70%n", lat + 0.001, lon));

        JsonNode check = get("/images/" + imageId + "/ais").body().get("vessels").get(0);
        assertThat(check.get("verdict").asString()).isEqualTo("MATCHED");
        assertThat(check.get("ship").get("mmsi").asLong()).isEqualTo(563000003L);
        assertThat(check.get("ship").get("name").asString()).isEqualTo("RIGHT HERE");
        assertThat(check.get("distanceM").asDouble()).isBetween(100.0, 120.0);
        assertThat(darkAlerts()).isEmpty();
    }

    @Test
    void aPictureAnalysedAfterAisIsCheckedToo() throws InterruptedException {
        loadAis("strait.csv", FAR_SHIPS);
        String imageId = uploadedImageId();
        JsonNode vessel = vessel(imageId);
        long deadline = System.currentTimeMillis() + 3_000;
        while (darkAlerts().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(darkAlerts()).singleElement()
                .satisfies(a -> assertThat(a.get("detectionId").asString()).isEqualTo(vessel.get("id").asString()));
    }

    @Test
    void anUnreadableFileIsRefusedWithTheReason() {
        Res res = loadAis("bad.csv", "mmsi,when,where\n1,2,3\n");
        assertThat(res.status()).isEqualTo(400);
        assertThat(res.body().get("detail").asString()).contains("No time column");
        assertThat(loadAis("junk.csv", "mmsi,time,lat,lon\nx,y,z,w\n").body().get("detail").asString()).contains("None of the 1 rows");
        assertThat(get("/ais").body()).isEmpty();
    }

    @Test
    void anUnknownPictureIsNotFound() {
        assertThat(get("/images/00000000-0000-0000-0000-000000000000/ais").status()).isEqualTo(404);
    }
}
