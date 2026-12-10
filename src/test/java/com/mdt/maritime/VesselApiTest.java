package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

/** AIS in the open South China Sea, east of Singapore: a tanker meets another ship, a third goes silent. */
class VesselApiTest extends ApiTest {

    private static final Instant T0 = Instant.parse("2026-11-20T00:00:00Z");

    private static String csv() {
        StringBuilder csv = new StringBuilder("MMSI,BaseDateTime,LAT,LON,SOG,COG,VesselName,VesselType\n");
        for (int m = 0; m <= 240; m += 5) {
            String at = T0.plusSeconds(m * 60L).toString().replace("Z", "");
            csv.append(String.format(Locale.ROOT, "563000011,%s,2.0000,105.0000,0.3,90,DARK HORSE,80%n", at));
            csv.append(String.format(Locale.ROOT, "563000012,%s,2.0018,105.0000,0.3,90,NIGHT OWL,70%n", at));
        }
        // 12 knots east, silent from 01:00 to 06:00, seen again only 1 km on; so far inside the area this file covers
        // that it could not have sailed out of it and back in that time
        for (int m : new int[] {0, 30, 60, 360, 390}) {
            String at = T0.plusSeconds(m * 60L).toString().replace("Z", "");
            double lon = 105.7 + (m >= 360 ? 0.009 + (m - 360) * 0.0033 : m * 0.0033);
            csv.append(String.format(Locale.ROOT, "563000013,%s,1.3000,%.4f,12,90,QUIET ONE,70%n", at, lon));
        }
        // ordinary traffic far to the south-east, which with the two above sets the area the file covers
        for (int m = 0; m <= 240; m += 30) {
            String at = T0.plusSeconds(m * 60L).toString().replace("Z", "");
            csv.append(String.format(Locale.ROOT, "563000014,%s,0.5000,%.4f,12,90,FAR SIDE,70%n", at, 106.5 + m * 0.0033));
        }
        return csv.toString();
    }

    private List<JsonNode> suspicious() {
        List<JsonNode> found = new ArrayList<>();
        get("/alerts").body().forEach(a -> {
            if (a.get("kind").asString().equals("SUSPICIOUS")) {
                found.add(a);
            }
        });
        return found;
    }

    @Test
    void aShipThatKeepsJumpingRaisesOneAlertWhileItIsOpen() {
        // two transmitters sharing one MMSI, 30 km apart, heard in turn every 5 minutes for an hour
        StringBuilder csv = new StringBuilder("MMSI,BaseDateTime,LAT,LON,SOG,COG,VesselName,VesselType\n");
        for (int m = 0; m <= 60; m += 5) {
            String at = T0.plusSeconds(m * 60L).toString().replace("Z", "");
            csv.append(String.format(Locale.ROOT, "563000020,%s,1.3000,%.4f,10,90,TWO VOICES,70%n", at, m % 10 == 0 ? 105.7 : 105.97));
        }
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", file("jumps.csv", csv.toString().getBytes(StandardCharsets.UTF_8)));
        assertThat(postForm("/ais", form).status()).isEqualTo(201);

        List<String> jumps = new ArrayList<>();
        get("/vessels/events").body().forEach(e -> {
            if (e.get("kind").asString().equals("POSITION_JUMP") && e.get("confidence").asDouble() >= 0.7) {
                jumps.add(e.get("id").asString());
            }
        });
        assertThat(jumps).hasSizeGreaterThan(5);
        assertThat(suspicious()).filteredOn(a -> a.get("mmsi").asLong() == 563000020L).hasSize(1);
    }

    @Test
    void findsAMeetingAtSeaAndASilentShipOnceAisIsLoadedAndReconstructsEachShipsPast() {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", file("south-china-sea.csv", csv().getBytes(StandardCharsets.UTF_8)));
        Res loaded = postForm("/ais", form);
        assertThat(loaded.status()).as("%s", loaded.body()).isEqualTo(201);

        JsonNode events = get("/vessels/events").body();
        List<String> kinds = new ArrayList<>();
        events.forEach(e -> kinds.add(e.get("kind").asString()));
        assertThat(kinds).contains("MEETING", "AIS_GAP", "LOITERING");
        events.forEach(e -> {
            if (e.get("kind").asString().equals("MEETING")) {
                assertThat(e.get("mmsi").asLong()).isEqualTo(563000011L);
                assertThat(e.get("otherMmsi").asLong()).isEqualTo(563000012L);
                assertThat(e.get("confidence").asDouble()).isGreaterThanOrEqualTo(0.7);
                assertThat(e.get("explanation").get("factors").toString()).contains("A tanker is involved");
            }
        });

        assertThat(suspicious()).anySatisfy(a -> {
            assertThat(a.get("detectionId").isNull()).isTrue();
            assertThat(a.get("eventId").asString()).isNotBlank();
            assertThat(a.get("mmsi").asLong()).isEqualTo(563000011L);
            assertThat(a.get("message").asString()).startsWith("Meeting: Met another ship at sea");
        }).anySatisfy(a -> assertThat(a.get("message").asString()).startsWith("AIS gap: AIS silent for 5 h at sea"));

        // loading the same file again finds nothing new
        int before = events.size();
        postForm("/ais", form);
        assertThat(get("/vessels/events").body().size()).isEqualTo(before);
        assertThat(post("/vessels/analyses", java.util.Map.of()).body().get("added").asInt()).isZero();
        // a check made with older rules or wording is brought up to date, not kept or doubled
        int alerts = get("/alerts").body().size();
        jdbc.update("update vessel_event set explanation = '{\"summary\":\"old\",\"factors\":[]}'::jsonb");
        jdbc.update("update alert set message = 'old' where kind = 'SUSPICIOUS'");
        String gap = suspicious().stream().filter(a -> a.get("mmsi").asLong() == 563000013L).findFirst().orElseThrow()
                .get("id").asString();
        assertThat(post("/alerts/" + gap + "/ack", java.util.Map.of()).status()).isEqualTo(200);
        assertThat(post("/vessels/analyses", java.util.Map.of()).body().get("added").asInt()).isZero();
        assertThat(get("/vessels/events").body()).hasSize(before)
                .noneSatisfy(e -> assertThat(e.get("explanation").get("summary").asString()).isEqualTo("old"));
        assertThat(get("/alerts").body().size()).as("no new alerts").isEqualTo(alerts);
        // an open alert says what the newest check found; one already acknowledged keeps what the operator saw
        assertThat(suspicious()).anySatisfy(a -> {
            assertThat(a.get("mmsi").asLong()).isEqualTo(563000011L);
            assertThat(a.get("message").asString()).startsWith("Meeting: Met another ship at sea");
        }).anySatisfy(a -> {
            assertThat(a.get("id").asString()).isEqualTo(gap);
            assertThat(a.get("message").asString()).isEqualTo("old");
        });

        JsonNode quiet = get("/vessels/563000013").body();
        assertThat(quiet.get("name").asString()).isEqualTo("QUIET ONE");
        assertThat(quiet.get("kind").asString()).isEqualTo("cargo ship");
        assertThat(quiet.get("reports").asInt()).isEqualTo(5);
        assertThat(quiet.get("track").size()).isEqualTo(5);
        List<String> timeline = new ArrayList<>();
        quiet.get("timeline").forEach(t -> timeline.add(t.get("what").asString()));
        assertThat(timeline).containsExactly("AIS", "AIS_GAP", "AIS");

        // a risk score with its reasons, and a written account made only from what was found
        assertThat(quiet.get("risk").get("parts").get(0).get("kind").asString()).isEqualTo("AIS_GAP");
        assertThat(quiet.get("summary").asString()).startsWith("QUIET ONE (MMSI 563000013, cargo ship) sent 5 AIS reports from")
                .contains("Worth a second look: AIS silent for 5 h at sea").contains("No satellite picture");
        JsonNode dark = get("/vessels/563000011").body();
        assertThat(dark.get("risk").get("parts").get(0).get("kind").asString()).isEqualTo("MEETING");
        assertThat(dark.get("risk").get("score").asDouble()).isGreaterThanOrEqualTo(0.63);
        assertThat(dark.get("summary").asString()).contains("met another ship at sea for 4 h", "with NIGHT OWL (MMSI 563000012)",
                "transfer at sea (transshipment)", "mostly from the meeting at sea");

        List<String> ships = new ArrayList<>();
        List<Double> risks = new ArrayList<>();
        get("/vessels").body().forEach(v -> {
            ships.add(v.get("mmsi").asString());
            risks.add(v.get("risk").asDouble());
        });
        assertThat(ships).containsExactlyInAnyOrder("563000011", "563000012", "563000013", "563000014");
        assertThat(risks).as("most worth a look first").isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(get("/vessels/123456789").status()).isEqualTo(404);

        // an analyst raises an alert for a finding with none, once however often asked
        String meeting = dark.get("events").valueStream().filter(e -> e.get("kind").asString().equals("MEETING"))
                .findFirst().orElseThrow().get("id").asString();
        jdbc.update("delete from alert where event_id = ?::uuid", meeting);
        assertThat(get("/vessels/563000011").body().get("alerted").toString()).doesNotContain(meeting);
        int open = get("/alerts").body().size();
        assertThat(post("/vessels/events/" + meeting + "/alert", java.util.Map.of()).status()).isEqualTo(204);
        assertThat(post("/vessels/events/" + meeting + "/alert", java.util.Map.of()).status()).isEqualTo(204);
        assertThat(get("/alerts").body().size()).isEqualTo(open + 1);
        assertThat(get("/vessels/563000011").body().get("alerted").toString()).contains(meeting);
        assertThat(post("/vessels/events/" + java.util.UUID.randomUUID() + "/alert", java.util.Map.of()).status()).isEqualTo(404);
    }
}
