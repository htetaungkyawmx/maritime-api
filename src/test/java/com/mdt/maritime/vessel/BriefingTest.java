package com.mdt.maritime.vessel;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ai.Explanation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BriefingTest {

    private static final Instant T0 = Instant.parse("2026-12-06T19:15:00Z");

    private static VesselService.EventResponse jump(int minute, double confidence, String summary) {
        Instant at = T0.plusSeconds(60L * minute);
        return new VesselService.EventResponse(UUID.randomUUID(), "POSITION_JUMP", 219000333L, null, "SKAW STAR", at,
                at.plusSeconds(60), 57.6, 10.6, confidence, new Explanation(summary, List.of()));
    }

    private static String brief(List<VesselService.EventResponse> events) {
        return Briefing.of(219000333L, "SKAW STAR", null, 1413, T0.minusSeconds(3600), T0.plusSeconds(3600), events, List.of(),
                RiskScore.of(events));
    }

    @Test
    void manyFindingsOfOneKindAreToldAsOneNamingTheStrongest() {
        List<VesselService.EventResponse> jumps = new ArrayList<>();
        for (int m = 0; m < 10; m++) {
            jumps.add(jump(m, m == 7 ? 0.9 : 0.68, m == 7 ? "Position jumped 22.1 km in 1 min, 717 knots" : "Position jumped 4 km"));
        }
        String text = brief(jumps);
        assertThat(text).contains("Worth a second look: 10 position jumps from 2026-12-06 19:15 to 19:25 UTC, the strongest: "
                + "position jumped 22.1 km in 1 min, 717 knots on 2026-12-06 19:22 UTC (90% sure).");
        assertThat(text).doesNotContain("Position jumped 4 km").doesNotContain("position jumped 4 km");
    }

    @Test
    void saysWhyAPictureMayMissTheShipForItsSensor() {
        VesselService.Sighting radar = new VesselService.Sighting(UUID.randomUUID(), T0, "Sentinel-1", "SAR", "NOT_SEEN", null, null,
                57.6, 10.6, null);
        String text = Briefing.of(219000333L, "SKAW STAR", null, 10, T0, T0, List.of(), List.of(radar), RiskScore.of(List.of()));
        assertThat(text).contains("One satellite picture shows no ship where its AIS put it (small boats can be too faint on radar).");
    }

    @Test
    void aFewFindingsOfOneKindAreEachTold() {
        String text = brief(List.of(jump(0, 0.7, "Position jumped 4 km"), jump(5, 0.8, "Position jumped 6 km")));
        assertThat(text).contains("Worth a second look: position jumped 4 km on 2026-12-06 19:15 UTC (70% sure); "
                + "position jumped 6 km on 2026-12-06 19:20 UTC (80% sure).");
    }
}
