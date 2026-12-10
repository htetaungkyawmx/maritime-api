package com.mdt.maritime.vessel;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ai.Explanation;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RiskScoreTest {

    private static final Instant T0 = Instant.parse("2026-11-20T00:00:00Z");

    private static VesselService.EventResponse found(String kind, double confidence) {
        return new VesselService.EventResponse(UUID.randomUUID(), kind, 563000011L, null, "DARK HORSE", T0, T0.plusSeconds(3600),
                2.0, 105.0, confidence, new Explanation("test", List.of()));
    }

    @Test
    void nothingFoundIsNoRisk() {
        RiskScore.Risk risk = RiskScore.of(List.of());
        assertThat(risk.score()).isZero();
        assertThat(risk.level()).isEqualTo("NONE");
        assertThat(risk.parts()).isEmpty();
    }

    @Test
    void kindsCombineAsIndependentSignsStrongestFirst() {
        // a meeting 80% sure alone: 0.9 × 0.8
        assertThat(RiskScore.of(List.of(found("MEETING", 0.8))).score()).isEqualTo(0.72);
        assertThat(RiskScore.of(List.of(found("MEETING", 0.8))).level()).isEqualTo("HIGH");

        // with an AIS gap 70% sure (0.7 × 0.7 = 0.49): 1 − 0.28 × 0.51
        RiskScore.Risk risk = RiskScore.of(List.of(found("AIS_GAP", 0.7), found("MEETING", 0.8)));
        assertThat(risk.score()).isEqualTo(0.86);
        assertThat(risk.parts()).extracting(RiskScore.Part::kind).containsExactly("MEETING", "AIS_GAP");
        assertThat(risk.parts().getFirst().why()).startsWith("80% sure × weight 0.9: ship-to-ship transfers");
    }

    @Test
    void onlyTheStrongestOfAKindCounts() {
        RiskScore.Risk many = RiskScore.of(List.of(found("LOITERING", 0.5), found("LOITERING", 0.6), found("LOITERING", 0.4)));
        assertThat(many.score()).isEqualTo(0.3);
        assertThat(many.level()).isEqualTo("LOW");
        assertThat(many.parts()).hasSize(1);
    }

    @Test
    void levels() {
        assertThat(RiskScore.level(0.7)).isEqualTo("HIGH");
        assertThat(RiskScore.level(0.69)).isEqualTo("MEDIUM");
        assertThat(RiskScore.level(0.4)).isEqualTo("MEDIUM");
        assertThat(RiskScore.level(0.39)).isEqualTo("LOW");
    }
}
