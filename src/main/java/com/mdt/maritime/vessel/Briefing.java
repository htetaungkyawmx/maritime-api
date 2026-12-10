package com.mdt.maritime.vessel;

import com.mdt.maritime.common.Times;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A short written account of a ship's past for an analyst: what it did, what is worth a look, what the satellite
 * pictures show, and the risk score. Every sentence comes from a finding or a picture; nothing is guessed.
 */
final class Briefing {

    /** From this many findings of one kind on, they are told as one: real AIS can repeat a fault every minute. */
    static final int GROUP_FROM = 4;

    private static final Map<String, String> PLURAL = Map.of("MEETING", "meetings at sea", "AIS_GAP", "AIS gaps",
            "LOITERING", "long stops", "POSITION_JUMP", "position jumps", "IDENTITY_CHANGE", "changes of identity");

    private Briefing() {
    }

    static String of(long mmsi, String name, String kind, int reports, Instant first, Instant last,
                     List<VesselService.EventResponse> events, List<VesselService.Sighting> sightings, RiskScore.Risk risk) {
        return of(mmsi, name, kind, reports, first, last, events, Map.of(), List.of(), sightings, risk);
    }

    /** {@code others}: how to call the other ship of a meeting, by MMSI; one missing is called by its MMSI. */
    static String of(long mmsi, String name, String kind, int reports, Instant first, Instant last,
                     List<VesselService.EventResponse> events, Map<Long, String> others, List<PortCalls.Call> calls,
                     List<VesselService.Sighting> sightings, RiskScore.Risk risk) {
        List<String> out = new ArrayList<>();
        String who = name == null ? "An unnamed ship (MMSI %d%s)".formatted(mmsi, kind == null ? "" : ", " + kind)
                : "%s (MMSI %d%s)".formatted(name, mmsi, kind == null ? "" : ", " + kind);
        out.add("%s sent %,d AIS reports from %s.".formatted(who, reports, Times.span(first, last)));
        if (!calls.isEmpty()) {
            out.add(portCalls(calls));
        }

        List<VesselService.EventResponse> found = events.stream().sorted(Comparator.comparing(VesselService.EventResponse::startedAt))
                .toList();
        if (found.isEmpty()) {
            out.add("Its track shows nothing worth a second look: no meeting at sea, AIS gap, long stop, position jump or change of identity.");
        } else {
            out.add("Worth a second look: " + String.join("; ", findings(mmsi, found, others)) + ".");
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
                Set<String> sensors = sightings.stream().filter(s -> !s.status().equals("SEEN")).map(VesselService.Sighting::sensor)
                        .collect(Collectors.toSet());
                String why = sensors.contains("SAR") && sensors.size() == 1 ? "small boats can be too faint on radar"
                        : sensors.contains("SAR") ? "cloud can hide a ship in optical pictures, and small boats can be too faint on radar"
                        : "cloud can hide a ship in optical pictures";
                pictures.add("%s no ship where its AIS put it (%s)".formatted(pictures(missing, "shows", "show"), why));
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

    /** One clause per finding, in time order; many of one kind become one clause naming the strongest. */
    private static List<String> findings(long mmsi, List<VesselService.EventResponse> found, Map<Long, String> others) {
        Map<String, List<VesselService.EventResponse>> byKind = found.stream()
                .collect(Collectors.groupingBy(VesselService.EventResponse::kind));
        List<String> clauses = new ArrayList<>();
        Set<String> told = new HashSet<>();
        for (VesselService.EventResponse e : found) {
            List<VesselService.EventResponse> same = byKind.get(e.kind());
            if (same.size() < GROUP_FROM) {
                clauses.add(finding(mmsi, e, others));
            } else if (told.add(e.kind())) {
                VesselService.EventResponse strongest = same.stream()
                        .max(Comparator.comparingDouble(VesselService.EventResponse::confidence)).orElseThrow();
                Instant last = same.stream().map(VesselService.EventResponse::endedAt).max(Comparator.naturalOrder()).orElseThrow();
                clauses.add("%d %s from %s, the strongest: %s".formatted(same.size(),
                        PLURAL.getOrDefault(e.kind(), words(e.kind()) + "s"), Times.span(e.startedAt(), last), finding(mmsi, strongest, others)));
            }
        }
        return clauses;
    }

    /** "It was in port at Skagen (8 h 20 min)." or, for many, "It made 12 port calls: Skagen 7, Strandby 5." */
    static String portCalls(List<PortCalls.Call> calls) {
        if (calls.size() <= 3) {
            return "It was in port at " + calls.stream().map(c -> "%s (%s%s)".formatted(c.port(), c.fromStart() || c.toEnd() ? "at least " : "",
                    TrackAnalyser.duration(c.stay()))).collect(Collectors.joining(calls.size() == 2 ? " and " : ", ")) + ".";
        }
        Map<String, Long> byPort = calls.stream().collect(Collectors.groupingBy(PortCalls.Call::port, java.util.LinkedHashMap::new,
                Collectors.counting()));
        return "It made %d port calls: %s.".formatted(calls.size(), byPort.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).map(e -> e.getKey() + " " + e.getValue())
                .collect(Collectors.joining(", ")));
    }

    /** The other ship of a meeting, seen from {@code mmsi}'s side. */
    static long other(long mmsi, VesselService.EventResponse e) {
        return e.otherMmsi() == mmsi ? e.mmsi() : e.otherMmsi();
    }

    private static String finding(long mmsi, VesselService.EventResponse e, Map<Long, String> others) {
        String what = e.explanation().summary();
        what = what.startsWith("AIS") ? what : Character.toLowerCase(what.charAt(0)) + what.substring(1);
        String other = e.otherMmsi() == null ? ""
                : ", with " + others.getOrDefault(other(mmsi, e), "MMSI %d".formatted(other(mmsi, e)));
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
