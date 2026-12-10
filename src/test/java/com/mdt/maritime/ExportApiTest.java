package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Results and search areas leave the dashboard as GeoJSON and KML for SAR planning tools. */
class ExportApiTest extends ApiTest {

    private static final Map<String, Object> DRIFT = Map.of("hours", 24, "windSpeedMps", 8, "windFromDeg", 270,
            "currentSpeedMps", 0.4, "currentTowardDeg", 90);

    @Test
    void searchAreaFollowsIamsarAndExportsAsGeoJsonAndKml() {
        String imageId = uploadedImageId();
        JsonNode job = detectIn(imageId);
        String raftId = get("/detections?jobId=" + job.get("id").asString()).body().get("features").get(0).get("id").asString();
        Res drift = post("/detections/" + raftId + "/drift", DRIFT);
        assertThat(drift.status()).as("%s", drift.body()).isEqualTo(201);
        String base = "/detections/" + raftId + "/drift/" + drift.body().get("id").asString() + "/search-area";

        JsonNode plan = get(base).body();
        assertThat(plan.get("hour").asInt()).isEqualTo(24);
        double drifted = plan.get("driftNm").asDouble();
        assertThat(drifted).isPositive();
        // E = √(X² + Y² + De²) with De = 30% of the drift; R = 1.1 E for a first search
        double e = Math.sqrt(0.01 + 0.01 + Math.pow(0.3 * drifted, 2));
        assertThat(plan.get("eNm").asDouble()).isCloseTo(e, org.assertj.core.data.Offset.offset(0.02));
        assertThat(plan.get("radiusNm").asDouble()).isCloseTo(1.1 * e, org.assertj.core.data.Offset.offset(0.03));
        assertThat(plan.get("driftTowardDeg").asDouble()).isBetween(45.0, 135.0); // pushed east by wind and current
        assertThat(plan.get("square").size()).isEqualTo(5);
        assertThat(plan.get("rectangleLengthNm").asDouble()).isPositive();
        assertThat(plan.get("pattern").asString()).isNotBlank();
        assertThat(plan.get("explanation").get("factors").toString()).contains("E = √(X² + Y² + De²)");

        JsonNode later = get(base + "?hour=6&factor=2.0").body();
        assertThat(later.get("hour").asInt()).isEqualTo(6);
        assertThat(later.get("factor").asDouble()).isEqualTo(2.0);

        JsonNode geo = get(base + "?format=geojson").body();
        assertThat(geo.get("type").asString()).isEqualTo("FeatureCollection");
        assertThat(geo.get("features").toString()).contains("Datum", "IAMSAR search square", "90% of the runs");

        String kml = new String(download(base + "?format=kml"), StandardCharsets.UTF_8);
        assertThat(kml).startsWith("<?xml").contains("<kml xmlns=\"http://www.opengis.net/kml/2.2\">", "IAMSAR search square", "<Polygon>");

        String detections = new String(download("/detections/export.kml?imageId=" + imageId), StandardCharsets.UTF_8);
        assertThat(detections).contains("<Placemark>", "life raft").doesNotContain("&&");

        assertThat(get(base + "?format=shapefile").status()).isEqualTo(400);
    }
}
