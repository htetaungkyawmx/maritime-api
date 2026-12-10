package com.mdt.maritime.vessel;

import com.mdt.maritime.common.Times;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A short written account of a ship's past for an analyst: what it did, what is worth a look, what the satellite
 * pictures show, and the risk score. Every sentence comes from a finding or a picture; nothing is guessed.
 */
final class Briefing {

    private Briefing() {
    }

    static String of(long mmsi, String name, String kind, int reports, Instant first, Instant last,
                     List<VesselService.EventResponse> events, List<VesselService.Sighting> sightings, RiskScore.Risk risk) {
        List<String> out = new ArrayList<>();
        String who = name == null ? "An unnamed ship (MMSI %d%s)".formatted(mmsi, kind == null ? "" : ", " + kind)
                : "%s (MMSI %d%s)".formatted(name, mmsi, kind == null ? "" : ", " + kind);
        out.add("%s sent %,d AIS reports from %s.".formatted(who, reports, Times.span(first, last)));

        List<VesselService.EventResponse> found = events.stream().sorted(Comparator.comparing(VesselService.EventResponse::startedAt))
                .toList();
        if (found.isEmpty()) {
            out.add("Its track shows nothing worth a second look: no meeting at sea, AIS gap, long stop, position jump or change of identity.");
        } else {
            out.add("Worth a second look: " + found.stream().map(e -> finding(mmsi, e)).collect(Collectors.joining("; ")) + ".");
            Set<String> kinds = found.stream().map(VesselService.EventResponse::kind).collect(Collectors.toSet());
            if (kinds.contains("MEETING") && (kinds.contains("LOITERING") || kinds.contains("AIS_GAP"))) {
                out.add("A meeting at sea together with %s is the usual pattern of a transfer at sea (transshipment); other sources must confirm it."
                        .formatted(kinds.contains("AIS_GAP") ? "an AIS gap" : "a long stop"));
            }
            if (kinds.contains("IDENTITY_CHANGE") || kinds.contains("POSITION_JUMP")) {
                out.add("Changing names or impossible positions suggest the ship may be hiding who or where it is, though faulty equipment does the same.");
            }
        }

        long seen = sightings.stream().filter(s -> s.status().equals("SEEN")).count();
        long missing = sightings.size() - seen;
        if (sightings.isEmpty()) {
            out.add("No satellite picture loaded here was taken while it was in view.");
        } else {
            List<String> pictures = new ArrayList<>();
            if (seen > 0) {
                pictures.add("%s it where its AIS put it".formatted(pictures(seen, "shows", "show")));
            }
            if (missing > 0) {
                pictures.add("%s no ship where its AIS put it (cloud can hide a ship in optical pictures)"
                        .formatted(pictures(missing, "shows", "show")));
            }
            out.add(capitalise(String.join("; ", pictures)) + ".");
        }

        if (!risk.parts().isEmpty()) {
            RiskScore.Part top = risk.parts().getFirst();
            out.add(String.format(Locale.ROOT, "Risk score %.2f (%s), mostly from the %s (%.2f).", risk.score(),
                    risk.level().toLowerCase(Locale.ROOT), words(top.kind()), top.score()));
        }
        return String.join(" ", out);
    }

    private static String finding(long mmsi, VesselService.EventResponse e) {
        String what = e.explanation().summary();
        what = what.startsWith("AIS") ? what : Character.toLowerCase(what.charAt(0)) + what.substring(1);
        String other = e.otherMmsi() == null ? "" : ", with MMSI %d".formatted(e.otherMmsi() == mmsi ? e.mmsi() : e.otherMmsi());
        return String.format(Locale.ROOT, "%s%s on %s (%.0f%% sure)", what, other, Times.utc(e.startedAt()), 100 * e.confidence());
    }

    private static String pictures(long n, String one, String many) {
        return n == 1 ? "one satellite picture " + one : "%d satellite pictures %s".formatted(n, many);
    }

    static String words(String kind) {
        String k = kind.replace('_', ' ').toLowerCase(Locale.ROOT);
        return k.startsWith("ais") ? "AIS" + k.substring(3) : k.equals("meeting") ? "meeting at sea" : k;
    }

    private static String capitalise(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
