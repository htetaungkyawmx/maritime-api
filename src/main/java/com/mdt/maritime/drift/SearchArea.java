package com.mdt.maritime.drift;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.ai.Explanation.Factor;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A search plan for one hour of a drift prediction, laid out the way IAMSAR (the IMO and ICAO search and rescue
 * manual, volume II) plans a search for a point datum: the datum, the total probable error
 * E = √(X² + Y² + De²), a search square of radius R = f × E around the datum, and a suggested search pattern. Next to
 * it, the smallest rectangle along the drift that holds nine tenths of the model's runs. For planning; the SAR mission
 * coordinator decides.
 */
public final class SearchArea {

    static final double KM_PER_NM = 1.852;
    /** The object's position when it was seen: satellite pictures place it within a few tens of metres. */
    static final double DEFAULT_X_NM = 0.1;
    /** The searching unit's navigation error with GNSS. */
    static final double DEFAULT_Y_NM = 0.1;
    /** Drift error as a share of the distance drifted: the usual rule of thumb. */
    static final double DRIFT_ERROR_SHARE = 0.3;
    /** f for a first search; later searches widen it, commonly to 1.6, 2.0 and 2.3. */
    static final double FIRST_SEARCH_FACTOR = 1.1;

    /**
     * @param square     the IAMSAR square, sides 2R, along the drift; a ring of [lon, lat]
     * @param rectangle  the smallest rectangle along the drift holding nine tenths of the runs; null for old predictions
     * @param pattern    the suggested search pattern, with why
     */
    public record Plan(int hour, Instant time, double datumLat, double datumLon, double driftNm, double driftTowardDeg,
                       double xNm, double yNm, double deNm, double eNm, double factor, double radiusNm, double squareAreaNm2,
                       List<List<Double>> square, List<List<Double>> rectangle, Double rectangleLengthNm,
                       Double rectangleWidthNm, Double rectangleAreaNm2, String pattern, Explanation explanation) {
    }

    private SearchArea() {
    }

    /** @param factor f in R = f × E; null for a first search */
    public static Plan plan(DriftPrediction p, int hour, Double factor) {
        List<DriftPoint> path = p.getPath();
        int h = Math.clamp(hour, 0, path.size() - 1);
        DriftPoint start = path.getFirst();
        DriftPoint datum = path.get(h);
        double driftNm = km(start.lat(), start.lon(), datum.lat(), datum.lon()) / KM_PER_NM;
        double bearing = driftNm < 0.01 ? 0 : bearing(start.lat(), start.lon(), datum.lat(), datum.lon());
        double f = factor == null ? FIRST_SEARCH_FACTOR : factor;
        double de = DRIFT_ERROR_SHARE * driftNm;
        double e = Math.sqrt(DEFAULT_X_NM * DEFAULT_X_NM + DEFAULT_Y_NM * DEFAULT_Y_NM + de * de);
        double r = f * e;
        List<List<Double>> square = box(datum.lat(), datum.lon(), bearing, -r, r, -r, r);

        List<List<Double>> rectangle = null;
        Double length = null;
        Double width = null;
        Spread.Hour zones = p.getSpread() == null ? null
                : p.getSpread().hours().stream().filter(z -> z.hour() == h).findFirst().orElse(null);
        if (zones != null && !zones.zone90().isEmpty()) {
            double minA = Double.MAX_VALUE;
            double maxA = -Double.MAX_VALUE;
            double minC = Double.MAX_VALUE;
            double maxC = -Double.MAX_VALUE;
            for (List<List<Double>> ring : zones.zone90()) {
                for (List<Double> v : ring) {
                    double[] ac = alongAcross(datum.lat(), datum.lon(), bearing, v.get(1), v.get(0));
                    minA = Math.min(minA, ac[0]);
                    maxA = Math.max(maxA, ac[0]);
                    minC = Math.min(minC, ac[1]);
                    maxC = Math.max(maxC, ac[1]);
                }
            }
            // the searching unit's own error on every side
            minA -= DEFAULT_Y_NM;
            maxA += DEFAULT_Y_NM;
            minC -= DEFAULT_Y_NM;
            maxC += DEFAULT_Y_NM;
            rectangle = box(datum.lat(), datum.lon(), bearing, minA, maxA, minC, maxC);
            length = round(maxA - minA);
            width = round(maxC - minC);
        }

        String pattern = pattern(r, length, width);
        List<Factor> factors = new ArrayList<>();
        factors.add(new Factor("datum", String.format(Locale.ROOT, "%.4f, %.4f at %s UTC, %.1f NM toward %03.0f° from where it was seen",
                datum.lat(), datum.lon(), p.getStartTime().plus(Duration.ofHours(h)), driftNm, bearing)));
        factors.add(new Factor("errors", String.format(Locale.ROOT,
                "X = %.1f NM (position when seen), Y = %.1f NM (searcher's navigation, GNSS), De = %.2f NM (30%% of the drift)",
                DEFAULT_X_NM, DEFAULT_Y_NM, de)));
        factors.add(new Factor("radius", String.format(Locale.ROOT, "E = √(X² + Y² + De²) = %.2f NM; R = %.1f × E = %.2f NM; "
                + "square of %.1f × %.1f NM along the drift", e, f, r, 2 * r, 2 * r)));
        if (length != null) {
            factors.add(new Factor("model", String.format(Locale.ROOT, "%.1f × %.1f NM along the drift holds nine tenths of the "
                    + "model's %d runs at this hour (%.0f km² for the tightest outline)", length, width, p.getSpread().runs(), zones.area90Km2())));
            if (zones.ashoreShare() > 0) {
                factors.add(new Factor("shore", "%.0f%% of the runs have reached land by this hour: search the shore too"
                        .formatted(100 * zones.ashoreShare())));
            }
        }
        factors.add(new Factor("pattern", pattern));
        factors.add(new Factor("caution", "For planning. Track spacing comes from the searching unit's sweep width for this "
                + "object and the weather (IAMSAR volume II); the SAR mission coordinator decides"));
        return new Plan(h, p.getStartTime().plus(Duration.ofHours(h)), datum.lat(), datum.lon(), round(driftNm), Math.round(bearing),
                DEFAULT_X_NM, DEFAULT_Y_NM, round(de), round(e), f, round(r), round(4 * r * r), square, rectangle, length, width,
                length == null ? null : round(length * width),
                pattern, new Explanation(String.format(Locale.ROOT, "Search %.1f × %.1f NM around the datum %d h after it was seen",
                2 * r, 2 * r, h), factors));
    }

    /** IAMSAR's rules of thumb: a small, well-known area suits a pattern centred on the datum; a long one, parallel legs. */
    static String pattern(double radiusNm, Double lengthNm, Double widthNm) {
        double longest = lengthNm == null ? 2 * radiusNm : Math.max(lengthNm, 2 * radiusNm);
        if (radiusNm <= 2 && longest <= 5) {
            return "Sector search (VS) or expanding square (SS) from the datum: the area is small and the datum well known";
        }
        if (lengthNm != null && widthNm != null && lengthNm >= 1.5 * widthNm) {
            return "Parallel sweep (PS) with legs along the drift: the likely area is %.1f times longer than wide".formatted(lengthNm / widthNm);
        }
        if (longest <= 10) {
            return "Expanding square (SS) for one unit, or parallel sweep (PS) for several";
        }
        return "Parallel sweep (PS), split between units: the area is large";
    }

    /** A rectangle in along/across-drift nautical miles around the datum, as a closed ring of [lon, lat]. */
    static List<List<Double>> box(double lat, double lon, double bearing, double minA, double maxA, double minC, double maxC) {
        double[][] corners = {{minA, minC}, {maxA, minC}, {maxA, maxC}, {minA, maxC}, {minA, minC}};
        List<List<Double>> ring = new ArrayList<>();
        double b = Math.toRadians(bearing);
        for (double[] c : corners) {
            // along points toward the bearing, across 90° to its right
            double northNm = c[0] * Math.cos(b) - c[1] * Math.sin(b);
            double eastNm = c[0] * Math.sin(b) + c[1] * Math.cos(b);
            double dLat = northNm * KM_PER_NM / 111.195;
            double dLon = eastNm * KM_PER_NM / (111.195 * Math.cos(Math.toRadians(lat)));
            ring.add(List.of(round6(lon + dLon), round6(lat + dLat)));
        }
        return ring;
    }

    private static double[] alongAcross(double lat0, double lon0, double bearing, double lat, double lon) {
        double northNm = (lat - lat0) * 111.195 / KM_PER_NM;
        double eastNm = (lon - lon0) * 111.195 * Math.cos(Math.toRadians(lat0)) / KM_PER_NM;
        double b = Math.toRadians(bearing);
        return new double[] {northNm * Math.cos(b) + eastNm * Math.sin(b), -northNm * Math.sin(b) + eastNm * Math.cos(b)};
    }

    static double km(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double a = Math.pow(Math.sin((p2 - p1) / 2), 2)
                + Math.cos(p1) * Math.cos(p2) * Math.pow(Math.sin(Math.toRadians(lon2 - lon1) / 2), 2);
        return 2 * 6371.0088 * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    static double bearing(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static double round6(double v) {
        return Math.round(v * 1e6) / 1e6;
    }
}
