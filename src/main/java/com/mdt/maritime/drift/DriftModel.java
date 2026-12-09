package com.mdt.maritime.drift;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.ai.Explanation.Factor;
import com.mdt.maritime.common.LandMask;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Simple drift estimate: the object moves with the current, plus a share of the wind ("leeway")
 * that depends on how much of it sticks out of the water. Wind and current may change with time and place,
 * and the object stops where it meets land.
 *
 * <p>The leeway shares, uncertainty and confidence decay are approximations for a prototype. They are not
 * calibrated against real drift data and must not be used for a real rescue.
 */
@Component
@RequiredArgsConstructor
public class DriftModel {

    static final String NAME = "leeway-ensemble-v4";

    private static final Map<String, Double> LEEWAY = Map.of(
            "person", 0.012,
            "life_raft", 0.035,
            "capsized_boat", 0.02,
            "container", 0.02,
            "oil_spill", 0.03,
            // an ocean drifter buoy held about 15 m down by its drogue moves with the current; used to check the model
            "drifter_buoy", 0.001);
    private static final double DEFAULT_LEEWAY = 0.025;

    private static final double EARTH_RADIUS_KM = 6371.0088;
    private static final double METRES_PER_DEGREE = 111_195;
    private static final double START_RADIUS_KM = 0.5;
    /** Fitted to real buoys: with it the circle holds the buoy about nine times in ten (0.1 held it about 3 in 10). */
    private static final double CURRENT_ERROR_MPS = 0.3;
    private static final double LEEWAY_ERROR_SHARE = 0.3;
    private static final double CONFIDENCE_DECAY_HOURS = 72;

    /** Short enough not to jump over a small island. */
    private static final double MAX_STEP_METRES = 250;
    /** The coastline is off by about 500 m, so something just "inland" may really be floating. */
    private static final double SHORE_TOLERANCE_METRES = 1_000;

    private final LandMask land;

    /**
     * @param used       wind and current where the object was at the start of each hour
     * @param ashoreHour the hour by which the object has reached land, or null if it stays at sea
     */
    record Result(List<DriftPoint> path, List<Conditions> used, double confidence, Integer ashoreHour, Explanation explanation) {

        Result with(Factor extra) {
            List<Factor> factors = new ArrayList<>(explanation.factors());
            factors.add(extra);
            return new Result(path, used, confidence, ashoreHour, new Explanation(explanation.summary(), factors));
        }
    }

    private record Position(double lat, double lon) {
        Position move(double eastMetres, double northMetres) {
            double metresPerDegreeLon = METRES_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat)));
            return new Position(Math.clamp(lat + northMetres / METRES_PER_DEGREE, -90, 90),
                    wrap(lon + eastMetres / metresPerDegreeLon));
        }
    }

    private record Velocity(double east, double north) {
        static Velocity of(Conditions c, double leewayShare) {
            double leeway = leewayShare * c.windSpeedMps();
            double windToward = Math.toRadians(c.windFromDeg() + 180);
            double currentToward = Math.toRadians(c.currentTowardDeg());
            return new Velocity(c.currentSpeedMps() * Math.sin(currentToward) + leeway * Math.sin(windToward),
                    c.currentSpeedMps() * Math.cos(currentToward) + leeway * Math.cos(windToward));
        }

        double speed() {
            return Math.hypot(east, north);
        }
    }

    /** Where one object is at the start and at the end of each hour, and the hour it reached land (or null). */
    record Track(double[] lat, double[] lon, Integer ashoreHour) {
    }

    /** The share of wind speed at which this kind of object is pushed. */
    static double leewayShare(String label) {
        return LEEWAY.getOrDefault(label, DEFAULT_LEEWAY);
    }

    /**
     * Moves one object hour by hour, looking up wind and current again at every short step.
     *
     * @param used if not null, receives the wind and current where the object was at the start of each hour
     */
    Track track(double lat, double lon, double leewayShare, ConditionsField field, int hours, List<Conditions> used) {
        Position at = new Position(lat, lon);
        boolean afloat = !land.isLand(lat, lon);
        Integer ashoreHour = afloat || canReachWater(at, Velocity.of(field.at(lat, lon, 0), leewayShare)) ? null : 0;
        double[] lats = new double[hours + 1];
        double[] lons = new double[hours + 1];
        lats[0] = lat;
        lons[0] = lon;
        for (int hour = 1; hour <= hours; hour++) {
            if (used != null) {
                used.add(field.at(at.lat(), at.lon(), hour - 1));
            }
            double secondsLeft = 3600;
            while (secondsLeft > 0 && ashoreHour == null) {
                Velocity v = Velocity.of(field.at(at.lat(), at.lon(), hour - 1), leewayShare);
                double seconds = v.speed() * secondsLeft <= MAX_STEP_METRES ? secondsLeft : MAX_STEP_METRES / v.speed();
                Position next = at.move(v.east() * seconds, v.north() * seconds);
                boolean onLand = land.isLand(next.lat(), next.lon());
                if (onLand && afloat) {
                    ashoreHour = hour;
                } else {
                    afloat |= !onLand;
                    at = next;
                }
                secondsLeft -= seconds;
            }
            lats[hour] = at.lat();
            lons[hour] = at.lon();
        }
        return new Track(lats, lons, ashoreHour);
    }

    /**
     * @param field  wind and current at each place and hour; looked up again at every step
     * @param source where the wind and current came from, for the explanation
     */
    Result predict(String label, double lat, double lon, double detectionConfidence,
                   ConditionsField field, String source, int hours) {
        double leewayShare = leewayShare(label);
        List<Conditions> used = new ArrayList<>();
        Track track = track(lat, lon, leewayShare, field, hours, used);
        Integer ashoreHour = track.ashoreHour();
        Position start = new Position(lat, lon);
        Position at = new Position(track.lat()[hours], track.lon()[hours]);
        double radiusKm = START_RADIUS_KM;
        List<DriftPoint> path = new ArrayList<>(List.of(point(0, start, radiusKm, detectionConfidence)));
        for (int hour = 1; hour <= hours; hour++) {
            radiusKm += (CURRENT_ERROR_MPS + LEEWAY_ERROR_SHARE * leewayShare * used.get(hour - 1).windSpeedMps()) * 3.6;
            path.add(point(hour, new Position(track.lat()[hour], track.lon()[hour]), radiusKm,
                    detectionConfidence * Math.exp(-hour / CONFIDENCE_DECAY_HOURS)));
        }

        DriftPoint last = path.getLast();
        double leeway = used.stream().mapToDouble(c -> leewayShare * c.windSpeedMps()).average().orElse(0);
        double current = used.stream().mapToDouble(Conditions::currentSpeedMps).average().orElse(0);
        double windPercent = 100 * leeway / Math.max(1e-9, leeway + current);
        return new Result(path, used, last.confidence(), ashoreHour, new Explanation(
                summary(distanceKm(start, at), compass(bearing(start, at)), hours, ashoreHour, windPercent), List.of(
                new Factor("conditions", source),
                new Factor("wind", describe(used, Conditions::windSpeedMps, Conditions::windFromDeg, "from", 1)),
                new Factor("current", describe(used, Conditions::currentSpeedMps, Conditions::currentTowardDeg, "toward", 2)),
                new Factor("leeway", String.format(Locale.ROOT, "%s moves at about %.1f%% of wind speed", label, leewayShare * 100)),
                new Factor("coastline", "Stops where it meets land; the coastline used is accurate to about 500 m"),
                new Factor("uncertainty", String.format(Locale.ROOT, "rough search radius grows to %.1f km", last.radiusKm())),
                new Factor("confidence", "Estimate that falls with time; not yet calibrated against real drift data"))));
    }

    private boolean canReachWater(Position from, Velocity v) {
        if (v.speed() < 1e-6) {
            return false;
        }
        double east = v.east() / v.speed() * MAX_STEP_METRES;
        double north = v.north() / v.speed() * MAX_STEP_METRES;
        for (double moved = MAX_STEP_METRES; moved <= SHORE_TOLERANCE_METRES; moved += MAX_STEP_METRES) {
            from = from.move(east, north);
            if (!land.isLand(from.lat(), from.lon())) {
                return true;
            }
        }
        return false;
    }

    private static DriftPoint point(int hour, Position p, double radiusKm, double confidence) {
        return new DriftPoint(hour, round(p.lat(), 5), round(p.lon(), 5), round(radiusKm, 2), round(confidence, 3));
    }

    private static String summary(double km, String toward, int hours, Integer ashoreHour, double windPercent) {
        if (ashoreHour != null && ashoreHour == 0) {
            return "Already on land, so no drift is expected";
        }
        if (km < 0.05) {
            return ashoreHour == null ? "Almost no drift expected in %d h".formatted(hours)
                    : "Next to the shore and pushed onto it, so almost no drift is expected";
        }
        String move = ashoreHour == null
                ? String.format(Locale.ROOT, "Expected to drift %.1f km toward %s in %d h", km, toward, hours)
                : String.format(Locale.ROOT, "Expected to drift %.1f km toward %s and reach shore within %d h", km, toward, ashoreHour);
        return move + String.format(Locale.ROOT, ": %.0f%% of the push is wind, %.0f%% is current", windPercent, 100 - windPercent);
    }

    /** "8.0 m/s from NW" when steady, "2.1–8.3 m/s, mostly from NW" when it changes. */
    private static String describe(List<Conditions> hourly, ToDoubleFunction<Conditions> speed,
                                   ToDoubleFunction<Conditions> direction, String word, int decimals) {
        DoubleSummaryStatistics speeds = hourly.stream().mapToDouble(speed).summaryStatistics();
        String number = "%." + decimals + "f";
        if (hourly.stream().distinct().count() == 1) {
            return String.format(Locale.ROOT, number + " m/s %s %s", speeds.getMax(), word,
                    compass(direction.applyAsDouble(hourly.getFirst())));
        }
        double east = 0;
        double north = 0;
        for (Conditions c : hourly) {
            double angle = Math.toRadians(direction.applyAsDouble(c));
            east += speed.applyAsDouble(c) * Math.sin(angle);
            north += speed.applyAsDouble(c) * Math.cos(angle);
        }
        return String.format(Locale.ROOT, number + "–" + number + " m/s, mostly %s %s", speeds.getMin(), speeds.getMax(),
                word, compass(Math.toDegrees(Math.atan2(east, north))));
    }

    private static double distanceKm(Position a, Position b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(wrap(b.lon() - a.lon()));
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    private static double bearing(Position a, Position b) {
        double east = wrap(b.lon() - a.lon()) * Math.cos(Math.toRadians((a.lat() + b.lat()) / 2));
        return Math.toDegrees(Math.atan2(east, b.lat() - a.lat()));
    }

    private static String compass(double degrees) {
        String[] names = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return names[Math.floorMod(Math.round(degrees / 45), names.length)];
    }

    private static double wrap(double lon) {
        return lon > 180 ? lon - 360 : lon < -180 ? lon + 360 : lon;
    }

    private static double round(double value, int digits) {
        double scale = Math.pow(10, digits);
        return Math.round(value * scale) / scale;
    }
}
