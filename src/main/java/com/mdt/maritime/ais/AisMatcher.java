package com.mdt.maritime.ais;

import com.mdt.maritime.common.LandMask;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Decides which ships seen in a picture also broadcast their position over AIS. Each ship's AIS track is moved to
 * the moment the picture was taken; a vessel with no AIS ship close enough is "dark".
 *
 * <p>How close is close enough grows with how much is guessed: the time to the nearest AIS report, the ship's speed
 * and, for radar, the Doppler shift that makes moving ships appear off their true track.
 */
final class AisMatcher {

    /** AIS reports this far before or after the picture are used. */
    static final Duration WINDOW = Duration.ofMinutes(60);
    /** AIS data must reach to within this of the picture's time to say anything about it. */
    static final Duration REACH = Duration.ofMinutes(15);
    /** Position errors of the picture and of GPS, the ship's own length, and where the AIS antenna sits on it. */
    static final double BASE_M = 250;
    static final double MAX_M = 3000;
    /** Within this distance of the coast the detector does not look for ships: 300 m, or 800 m in satellite radar. */
    static final double SHORE_M = 300;
    static final double RADAR_SHORE_M = 800;
    /** A tug this close may be towing or pushing the object. */
    static final double TOW_M = 1000;
    /** Slant range ÷ satellite speed, typical of radar satellites: a ship moving 5 m/s toward it shows ~575 m off. */
    static final double RADAR_SECONDS = 115;
    static final double RADAR_MAX_M = 1000;
    /** Oil found this close to a dark vessel is worth naming. */
    static final double HAZARD_NEAR_M = 5000;

    private static final double M_PER_DEG = 111_195;
    private static final double MPS_PER_KN = 0.514444;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC);

    enum Verdict { MATCHED, DARK, NO_AIS_DATA }

    /** Why an AIS ship in the picture area was not matched, or that it was. */
    enum Seen { MATCHED, NOT_SEEN, NEAR_SHORE }

    record Picture(UUID imageId, Instant at, double minLon, double minLat, double maxLon, double maxLat, boolean radar) {

        boolean contains(double lat, double lon) {
            return lat >= minLat && lat <= maxLat && lon >= minLon && lon <= maxLon;
        }
    }

    record Vessel(UUID detectionId, double lat, double lon) {
    }

    record Hazard(String label, double lat, double lon) {
    }

    /** Where some AIS data reaches: the area and time span of one loaded file. */
    record Cover(String source, Instant first, Instant last, double minLat, double minLon, double maxLat, double maxLon) {
    }

    /**
     * Where an AIS ship was when the picture was taken.
     *
     * @param reportAt the AIS report nearest in time
     * @param how in words, how the position was worked out
     * @param toleranceM how far from here the ship may be seen and still count as this ship
     */
    record Ship(long mmsi, String name, String type, double lat, double lon, Double sogKn, Double cogDeg, Instant reportAt,
                String how, double toleranceM, UUID detectionId, Seen seen) {

        Ship seen(UUID detectionId, Seen seen) {
            return new Ship(mmsi, name, type, lat, lon, sogKn, cogDeg, reportAt, how, toleranceM, detectionId, seen);
        }

        String called() {
            String who = name == null ? "MMSI " + mmsi : "%s (MMSI %d)".formatted(name, mmsi);
            return type == null ? who : "%s, %s".formatted(who, article(type) + " " + type);
        }
    }

    record VesselCheck(UUID detectionId, Verdict verdict, Ship ship, Double distanceM, String explanation) {
    }

    /**
     * @param coverage which AIS data reaches this picture, in words
     * @param ships AIS ships inside the picture at the time it was taken
     */
    record Result(UUID imageId, Instant capturedAt, boolean covered, String coverage, List<VesselCheck> vessels, List<Ship> ships) {
    }

    private AisMatcher() {
    }

    static Result match(Picture picture, List<Vessel> vessels, Map<Long, List<AisReport>> tracks, List<Cover> covers,
                        List<Hazard> hazards, LandMask land) {
        List<Ship> ships = new ArrayList<>();
        for (List<AisReport> track : tracks.values()) {
            Ship ship = estimate(track, picture.at(), picture.radar());
            if (ship != null) {
                ships.add(ship);
            }
        }

        record Pair(Vessel vessel, Ship ship, double distance) {
        }
        List<Pair> pairs = new ArrayList<>();
        for (Vessel v : vessels) {
            for (Ship s : ships) {
                double d = metres(v.lat(), v.lon(), s.lat(), s.lon());
                if (d <= s.toleranceM()) {
                    pairs.add(new Pair(v, s, d));
                }
            }
        }
        // Closest first, relative to how far each ship may be: one ship explains one vessel.
        pairs.sort(Comparator.comparingDouble(p -> p.distance() / p.ship().toleranceM()));
        Set<UUID> matchedVessels = new HashSet<>();
        Set<Long> matchedShips = new HashSet<>();
        Map<UUID, Pair> best = new java.util.HashMap<>();
        for (Pair p : pairs) {
            if (!matchedVessels.contains(p.vessel().detectionId()) && !matchedShips.contains(p.ship().mmsi())) {
                matchedVessels.add(p.vessel().detectionId());
                matchedShips.add(p.ship().mmsi());
                best.put(p.vessel().detectionId(), p);
            }
        }

        List<VesselCheck> checks = new ArrayList<>();
        for (Vessel v : vessels) {
            Pair p = best.get(v.detectionId());
            List<Cover> reaching = covers.stream().filter(c -> reaches(c, picture.at(), v.lat(), v.lon())).toList();
            if (p != null) {
                Ship s = p.ship().seen(v.detectionId(), Seen.MATCHED);
                checks.add(new VesselCheck(v.detectionId(), Verdict.MATCHED, s, round(p.distance()),
                        "Matches %s. Its AIS position (%s) is %s from the ship in the picture; up to %s is allowed."
                                .formatted(s.called(), s.how(), distance(p.distance()), distance(s.toleranceM()))));
            } else if (reaching.isEmpty()) {
                checks.add(new VesselCheck(v.detectionId(), Verdict.NO_AIS_DATA, null, null,
                        "No AIS data is loaded for this place at %s UTC, so whether this ship reports itself is unknown."
                                .formatted(CLOCK.format(picture.at()))));
            } else {
                checks.add(dark(v, ships, matchedShips, hazards, picture.at()));
            }
        }

        List<Ship> inside = new ArrayList<>();
        for (Ship s : ships) {
            if (!picture.contains(s.lat(), s.lon())) {
                continue;
            }
            Pair p = best.values().stream().filter(x -> x.ship().mmsi() == s.mmsi()).findFirst().orElse(null);
            inside.add(p != null ? s.seen(p.vessel().detectionId(), Seen.MATCHED)
                    : s.seen(null, nearShore(land, s.lat(), s.lon(), picture.radar() ? RADAR_SHORE_M : SHORE_M)
                            ? Seen.NEAR_SHORE : Seen.NOT_SEEN));
        }
        inside.sort(Comparator.comparing(Ship::mmsi));

        boolean covered = covers.stream().anyMatch(c -> reaches(c, picture.at(), (picture.minLat() + picture.maxLat()) / 2,
                (picture.minLon() + picture.maxLon()) / 2));
        String coverage = covers.isEmpty() || !covered
                ? "No AIS data is loaded for this place and time"
                : "AIS from " + String.join(", ", covers.stream().filter(c -> reaches(c, picture.at(),
                        (picture.minLat() + picture.maxLat()) / 2, (picture.minLon() + picture.maxLon()) / 2))
                        .map(c -> "%s (%s to %s UTC)".formatted(c.source(), CLOCK.format(c.first()), CLOCK.format(c.last())))
                        .distinct().toList());
        return new Result(picture.imageId(), picture.at(), covered, coverage, checks, inside);
    }

    private static VesselCheck dark(Vessel v, List<Ship> ships, Set<Long> taken, List<Hazard> hazards, Instant at) {
        StringBuilder why = new StringBuilder("No AIS ship was close enough at %s UTC".formatted(CLOCK.format(at)));
        ships.stream()
                .min(Comparator.comparingDouble(s -> metres(v.lat(), v.lon(), s.lat(), s.lon())))
                .ifPresentOrElse(
                        s -> {
                            double m = metres(v.lat(), v.lon(), s.lat(), s.lon());
                            why.append("; the nearest, %s, was %s away%s.".formatted(s.called(), distance(m),
                                    taken.contains(s.mmsi()) ? " and matches another ship in the picture" : ""));
                            if (m <= TOW_M && s.type() != null && (s.type().equals("tug") || s.type().equals("towing vessel"))) {
                                why.append(" It may be a barge or ship that the %s tows or pushes, which need not carry AIS."
                                        .formatted(s.type()));
                            }
                        },
                        () -> why.append("; none reported nearby."));
        why.append(" Ships turn AIS off to hide illegal fishing, smuggling or oil dumping. Small boats may not have to"
                + " carry it, and a transmitter can fail.");
        hazards.stream()
                .filter(h -> metres(v.lat(), v.lon(), h.lat(), h.lon()) <= HAZARD_NEAR_M)
                .min(Comparator.comparingDouble(h -> metres(v.lat(), v.lon(), h.lat(), h.lon())))
                .ifPresent(h -> why.append(" It is %s from the %s seen in the same picture."
                        .formatted(distance(metres(v.lat(), v.lon(), h.lat(), h.lon())), h.label().replace('_', ' '))));
        return new VesselCheck(v.detectionId(), Verdict.DARK, null, null, why.toString());
    }

    static boolean reaches(Cover c, Instant at, double lat, double lon) {
        double margin = 0.05;
        return !c.first().isAfter(at.plus(REACH)) && !c.last().isBefore(at.minus(REACH))
                && lat >= c.minLat() - margin && lat <= c.maxLat() + margin && lon >= c.minLon() - margin && lon <= c.maxLon() + margin;
    }

    /** Where the ship was at {@code at}, from its reports sorted by time; null if none is within the window. */
    static Ship estimate(List<AisReport> track, Instant at, boolean radar) {
        AisReport before = null;
        AisReport after = null;
        for (AisReport r : track) {
            long gap = Duration.between(r.at(), at).getSeconds();
            if (Math.abs(gap) > WINDOW.getSeconds()) {
                continue;
            }
            if (!r.at().isAfter(at)) {
                before = r;
            } else if (after == null) {
                after = r;
            }
        }
        if (before == null && after == null) {
            return null;
        }
        AisReport nearest = before == null ? after
                : after == null ? before
                : Duration.between(before.at(), at).abs().compareTo(Duration.between(at, after.at()).abs()) <= 0 ? before : after;
        AisReport named = track.stream().filter(r -> r.name() != null).reduce((a, b) -> b).orElse(nearest);
        String type = track.stream().map(AisReport::shipType).filter(t -> t != null).reduce((a, b) -> b).orElse(null);

        double lat;
        double lon;
        double guessM;
        String how;
        Double speedMps = nearest.sogKn() == null ? null : nearest.sogKn() * MPS_PER_KN;
        Double cog = nearest.cogDeg();
        long nearGap = Math.abs(Duration.between(nearest.at(), at).getSeconds());
        if (nearGap <= 30) {
            lat = nearest.lat();
            lon = nearest.lon();
            guessM = 0;
            how = "reported at %s UTC".formatted(CLOCK.format(nearest.at()));
        } else if (before != null && after != null) {
            double f = (double) Duration.between(before.at(), at).getSeconds() / Duration.between(before.at(), after.at()).getSeconds();
            lat = before.lat() + f * (after.lat() - before.lat());
            lon = before.lon() + f * (after.lon() - before.lon());
            double span = Duration.between(before.at(), after.at()).getSeconds();
            if (speedMps == null) {
                speedMps = metres(before.lat(), before.lon(), after.lat(), after.lon()) / span;
            }
            guessM = 0.1 * speedMps * Math.min(f, 1 - f) * span;
            how = "between its reports at %s and %s UTC".formatted(CLOCK.format(before.at()), CLOCK.format(after.at()));
        } else {
            long dt = Duration.between(nearest.at(), at).getSeconds(); // negative when going back from a later report
            if (speedMps != null && cog != null) {
                double d = speedMps * dt;
                lat = nearest.lat() + d * Math.cos(Math.toRadians(cog)) / M_PER_DEG;
                lon = nearest.lon() + d * Math.sin(Math.toRadians(cog)) / (M_PER_DEG * Math.cos(Math.toRadians(nearest.lat())));
                guessM = 0.15 * speedMps * Math.abs(dt);
                how = String.format(Locale.ROOT, "moved %s %d min from its report at %s UTC at %.1f kn", dt >= 0 ? "on" : "back",
                        Math.round(Math.abs(dt) / 60.0), CLOCK.format(nearest.at()), nearest.sogKn());
            } else {
                lat = nearest.lat();
                lon = nearest.lon();
                guessM = 1.0 * Math.abs(dt); // it may have moved at an unknown speed
                how = "from its report at %s UTC, with no speed given".formatted(CLOCK.format(nearest.at()));
            }
        }
        double radarM = !radar ? 0 : speedMps == null ? 300 : Math.min(RADAR_MAX_M, RADAR_SECONDS * speedMps);
        double tolerance = Math.min(MAX_M, BASE_M + guessM + radarM);
        return new Ship(nearest.mmsi(), named.name(), type, round6(lat), round6(lon), nearest.sogKn(), cog, nearest.at(), how,
                round(tolerance), null, null);
    }

    /** On land, or within {@code metres} of it: in port or along the shore, where the detector does not look. */
    private static boolean nearShore(LandMask land, double lat, double lon, double metres) {
        if (land.isLand(lat, lon)) {
            return true;
        }
        for (double r = Math.min(300, metres); r <= metres; r += 250) {
            for (int bearing = 0; bearing < 360; bearing += 45) {
                double dLat = r * Math.cos(Math.toRadians(bearing)) / M_PER_DEG;
                double dLon = r * Math.sin(Math.toRadians(bearing)) / (M_PER_DEG * Math.cos(Math.toRadians(lat)));
                if (land.isLand(lat + dLat, lon + dLon)) {
                    return true;
                }
            }
        }
        return false;
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * 6_371_008.8 * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    private static String distance(double m) {
        return m < 1000 ? "%d m".formatted(Math.round(m / 10.0) * 10) : String.format(Locale.ROOT, "%.1f km", m / 1000);
    }

    private static String article(String word) {
        return "aeiou".indexOf(Character.toLowerCase(word.charAt(0))) >= 0 ? "an" : "a";
    }

    private static double round(double m) {
        return Math.round(m);
    }

    private static double round6(double deg) {
        return Math.round(deg * 1e6) / 1e6;
    }
}
