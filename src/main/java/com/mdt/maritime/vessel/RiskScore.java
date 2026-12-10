package com.mdt.maritime.vessel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * How strongly a ship's behaviour calls for a closer look, from 0 to 1, with what makes it up.
 *
 * <p>Each kind of finding has a weight: how strongly it points at wrongdoing rather than an innocent cause. A finding
 * adds its weight times how sure it is. Only the strongest finding of each kind counts, so many short gaps do not add up
 * to a high score; the kinds combine as independent signs, 1 − (1 − a)(1 − b)…
 *
 * <p>Satellite pictures are left out: a ship missing from an optical picture may be under cloud. They are shown beside
 * the score as evidence instead.
 */
public final class RiskScore {

    /** At or above: high. */
    public static final double HIGH = 0.7;
    /** At or above: medium. */
    public static final double MEDIUM = 0.4;

    private record Weight(double weight, String why) {
    }

    private static final Map<String, Weight> WEIGHTS = Map.of(
            "MEETING", new Weight(0.9, "ship-to-ship transfers move catch or cargo out of sight of ports"),
            "IDENTITY_CHANGE", new Weight(0.8, "a ship that changes its name or type may be hiding who it is"),
            "AIS_GAP", new Weight(0.7, "switching AIS off at sea hides where a ship goes"),
            "POSITION_JUMP", new Weight(0.6, "false positions hide where a ship is, though a faulty GPS does the same"),
            "LOITERING", new Weight(0.5, "waiting at sea has many innocent reasons, but it is also how ships meet"));

    /**
     * @param weight how strongly this kind of finding points at wrongdoing
     * @param score weight times confidence
     */
    public record Part(String kind, UUID eventId, double weight, double confidence, double score, String why) {
    }

    /** @param level HIGH, MEDIUM, LOW, or NONE when nothing was found */
    public record Risk(double score, String level, List<Part> parts) {
    }

    private RiskScore() {
    }

    public static Risk of(List<VesselService.EventResponse> events) {
        Map<String, VesselService.EventResponse> strongest = new LinkedHashMap<>();
        for (VesselService.EventResponse e : events) {
            strongest.merge(e.kind(), e, (a, b) -> b.confidence() > a.confidence() ? b : a);
        }
        List<Part> parts = new ArrayList<>();
        double clear = 1;
        for (VesselService.EventResponse e : strongest.values()) {
            Weight w = WEIGHTS.getOrDefault(e.kind(), new Weight(0.5, "behaviour worth a second look"));
            double score = w.weight() * e.confidence();
            clear *= 1 - score;
            parts.add(new Part(e.kind(), e.id(), w.weight(), e.confidence(), round(score), String.format(Locale.ROOT,
                    "%.0f%% sure × weight %.1f: %s", 100 * e.confidence(), w.weight(), w.why())));
        }
        parts.sort(Comparator.comparingDouble(Part::score).reversed());
        double score = round(1 - clear);
        return new Risk(score, level(score), parts);
    }

    static String level(double score) {
        return score >= HIGH ? "HIGH" : score >= MEDIUM ? "MEDIUM" : score > 0 ? "LOW" : "NONE";
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
