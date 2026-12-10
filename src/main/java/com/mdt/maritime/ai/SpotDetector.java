package com.mdt.maritime.ai;

import com.mdt.maritime.ai.Explanation.Factor;
import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.ai.RuleBasedDetector.Scene;
import com.mdt.maritime.ai.RuleBasedDetector.Shape;
import com.mdt.maritime.common.LandMask;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Finds objects in wide-area optical and thermal pictures (Sentinel-2 true colour, Landsat surface temperature) the
 * same way {@link SarShipDetector} does on radar: each pixel is compared with the sea in a ring around it (CFAR), so
 * haze, sun glint and warmer or cooler water across the picture do not matter.
 *
 * <p>Optical: large very bright areas are clouds, and the sea within {@link #CLOUD_BUFFER_M} of them is not searched;
 * long thin bright streaks are wakes or breaking waves and are left out. Thermal: spots warmer than the sea around
 * them. Thermal pixels are 100 m as measured, so nothing smaller than a large ship shows, and what it is cannot be
 * told: such spots are never called ships.
 */
final class SpotDetector {

    static final double GUARD_M = 300;
    static final double RING_M = 900;
    static final double K_SIGMAS = 5;
    /**
     * Optical: a ship is at least this many 8-bit levels brighter than the sea around it. A difference rather than a
     * ratio, because haze and sun glint lift the whole sea and shrink every ratio while ships still stand out.
     */
    static final double MIN_CONTRAST = 30;
    /** Thermal: a spot is at least this many kelvin warmer than the sea around it. */
    static final double MIN_WARMER_K = 1.5;
    /** Optical pixels at least this many times the sea's typical brightness (8-bit pictures top out at 255), in a large patch, are cloud. */
    static final double CLOUD_RATIO = 2.5;
    static final double MIN_CLOUD_KM2 = 0.08;
    static final double CLOUD_BUFFER_M = 1000;
    /** A bright streak longer than this and this many times longer than wide is a wake or a wave, not a ship. */
    static final double WAKE_MIN_M = 500;
    static final double WAKE_ASPECT = 8;
    static final double OPTICAL_BLUR_M = 10;
    /**
     * A ship's edge is sharp: the biggest step between neighbouring pixels near it is at least this share of its
     * contrast with the sea. Small clouds fade out over several pixels and score less. Measured on Sentinel-2 over the
     * Singapore Strait: cloud wisps 0.28 to 0.57, ships 0.52 and more.
     */
    static final double MIN_SHARPNESS = 0.5;
    /**
     * Spots closer than this, or than 0.8 of the longer one's length, are parts of one object, such as a hull and its
     * bridge. Two ships moored side by side can be merged too; the outline then covers both.
     */
    static final double SAME_OBJECT_M = 120;
    static final double THERMAL_BLUR_M = 100;
    static final double MIN_VESSEL_M = 15;
    static final double SMALL_MAX_CONFIDENCE = 0.65;
    static final double THERMAL_MAX_CONFIDENCE = 0.8;
    static final int MAX_FINDINGS = 500;
    /** Landsat surface temperature: kelvin = number × scale + offset; numbers this low have no temperature (cloud). */
    static final double KELVIN_SCALE = 0.00341802;
    static final double KELVIN_OFFSET = 149;
    static final double NO_TEMPERATURE = 300;

    private SpotDetector() {
    }

    private record Candidate(Found found, double peak, double x, double y, double lengthM) {
    }

    /** Ships in a true-colour picture with pixels of several metres. {@code s} holds brightness 0 to 255. */
    static List<Found> optical(Scene s, LandMask land) {
        boolean[] sea = SarShipDetector.seaMask(s, land);
        double typical = median(s.pixels(), sea);
        boolean[] cloud = clouds(s, sea, typical);
        int seaPixels = 0;
        int cloudy = 0;
        for (int i = 0; i < sea.length; i++) {
            if (sea[i]) {
                seaPixels++;
                if (cloud[i]) {
                    cloudy++;
                    sea[i] = false;
                }
            }
        }
        String cloudNote = seaPixels == 0 ? "No open sea in this picture"
                : String.format(Locale.ROOT, "%.0f%% of the sea here is under or next to cloud and was not searched",
                100.0 * cloudy / seaPixels);
        return find(s, sea, false, cloudNote);
    }

    /** Warm spots in a Landsat surface temperature picture. {@code s} holds Landsat's numbers, not kelvin. */
    static List<Found> thermal(Scene s, LandMask land) {
        float[] kelvin = new float[s.pixels().length];
        for (int i = 0; i < kelvin.length; i++) {
            float v = s.pixels()[i];
            kelvin[i] = v > NO_TEMPERATURE ? (float) (v * KELVIN_SCALE + KELVIN_OFFSET) : 0;
        }
        Scene k = new Scene(kelvin, s.width(), s.height(), s.minLon(), s.minLat(), s.maxLon(), s.maxLat());
        boolean[] sea = SarShipDetector.seaMask(k, land);
        int seaPixels = 0;
        for (boolean b : sea) {
            seaPixels += b ? 1 : 0;
        }
        String note = String.format(Locale.ROOT, "%.0f%% of the picture is sea with a temperature; cloud has none and was not searched",
                100.0 * seaPixels / sea.length);
        return find(k, sea, true, note);
    }

    private static List<Found> find(Scene s, boolean[] sea, boolean thermal, String context) {
        int w = s.width();
        int h = s.height();
        float[] v = s.pixels();
        double m = s.metresPerPixel();
        int guard = Math.max(2, (int) Math.round(GUARD_M / m / 2));
        int ring = Math.max(guard + 3, (int) Math.round(RING_M / m / 2));
        SarShipDetector.Integral sum = new SarShipDetector.Integral(w, h, i -> sea[i] ? v[i] : 0);
        SarShipDetector.Integral sq = new SarShipDetector.Integral(w, h, i -> sea[i] ? (double) v[i] * v[i] : 0);
        SarShipDetector.Integral count = new SarShipDetector.Integral(w, h, i -> sea[i] ? 1 : 0);
        int minRing = Math.max(8, (int) (0.3 * (Math.pow(2 * ring + 1, 2) - Math.pow(2 * guard + 1, 2))));

        boolean[] hit = new boolean[w * h];
        float[] background = new float[w * h];
        float[] spread = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (!sea[i]) {
                    continue;
                }
                double n = count.box(x, y, ring) - count.box(x, y, guard);
                if (n < minRing) {
                    continue;
                }
                double mean = (sum.box(x, y, ring) - sum.box(x, y, guard)) / n;
                double sd = Math.sqrt(Math.max(thermal ? 0.01 : 1, (sq.box(x, y, ring) - sq.box(x, y, guard)) / n - mean * mean));
                background[i] = (float) mean;
                spread[i] = (float) sd;
                hit[i] = thermal
                        ? v[i] - mean >= Math.max(K_SIGMAS * sd, MIN_WARMER_K)
                        : v[i] - mean >= Math.max(K_SIGMAS * sd, MIN_CONTRAST);
            }
        }

        List<Candidate> candidates = new ArrayList<>();
        for (int[] blob : RuleBasedDetector.components(hit, w, h)) {
            Candidate c = thermal ? warmSpot(s, blob, background, spread, context) : ship(s, blob, background, spread, context);
            if (c != null) {
                candidates.add(c);
            }
        }
        // strongest first; a weaker spot right next to a kept one is part of the same object
        candidates.sort(Comparator.comparingDouble(Candidate::peak).reversed());
        List<Candidate> kept = new ArrayList<>();
        for (Candidate c : candidates) {
            if (kept.stream().noneMatch(k -> Math.hypot(k.x() - c.x(), k.y() - c.y()) * m
                    <= Math.max(SAME_OBJECT_M, 0.8 * Math.max(k.lengthM(), c.lengthM())))) {
                kept.add(c);
            }
        }
        return kept.stream()
                .map(Candidate::found)
                .sorted(Comparator.comparingDouble((Found f) -> f.finding().confidence()).reversed())
                .limit(MAX_FINDINGS)
                .toList();
    }

    private static Candidate ship(Scene s, int[] blob, float[] background, float[] spread, String context) {
        float[] v = s.pixels();
        int peak = peak(blob, v);
        double sea = Math.max(background[peak], 1);
        double ratio = v[peak] / sea;
        double sigmas = (v[peak] - sea) / Math.max(1, spread[peak]);
        if (blob.length < 2 && v[peak] - sea < 2 * MIN_CONTRAST) {
            return null; // one bright pixel: a whitecap or noise
        }
        double m = s.metresPerPixel();
        double sharpness = sharpness(s, peak, sea);
        if (sharpness < MIN_SHARPNESS) {
            return null; // fades out gradually: a small cloud
        }
        Shape all = Shape.of(blob, s.width(), i -> Math.max(0, v[i] - sea));
        if (all.length() * m >= WAKE_MIN_M && all.length() >= WAKE_ASPECT * Math.max(1, all.width())) {
            return null; // a wake or a breaking wave
        }
        // the hull is the brightest part; a wake behind it is fainter
        double floor = sea + 0.5 * (v[peak] - sea);
        int[] core = Arrays.stream(blob).filter(i -> v[i] >= floor).toArray();
        Shape shape = Shape.of(core, s.width(), i -> Math.max(0, v[i] - sea));
        double lengthM = Math.max(m, Math.sqrt(Math.max(0, Math.pow(shape.length() * m, 2) - OPTICAL_BLUR_M * OPTICAL_BLUR_M)));
        double widthM = Math.clamp(Math.sqrt(Math.max(0, Math.pow(shape.width() * m, 2) - OPTICAL_BLUR_M * OPTICAL_BLUR_M)),
                Math.min(m, lengthM), lengthM);
        boolean vessel = lengthM >= MIN_VESSEL_M;
        // 5 standard deviations above the sea is a fair guess, 45 or more all but certain
        double sure = Math.clamp(0.55 + (sigmas - K_SIGMAS) * 0.01, 0.55, 0.95);
        double confidence = vessel ? sure : Math.min(SMALL_MAX_CONFIDENCE, sure * 0.85);
        String size = RuleBasedDetector.size(lengthM, widthM);
        String summary = vessel
                ? "Bright object about %s long on dark sea: a ship".formatted(size.split(" × ")[0])
                : "Small bright spot at sea: a small boat, a buoy, a whitecap or another object too small to tell apart";
        Found found = new Found(new AiEngine.Finding(vessel ? "vessel" : "unknown_object", RuleBasedDetector.round(confidence),
                s.lat(shape.y()), s.lon(shape.x()),
                new Explanation(summary, List.of(
                        new Factor("size", "About %s".formatted(size)),
                        new Factor("brightness", String.format(Locale.ROOT, "%.1f times as bright as the sea around it (%.0f standard deviations)",
                                ratio, sigmas)),
                        new Factor("edge", String.format(Locale.ROOT, "Sharp edge (%.2f; small clouds fade out and score below %.1f)",
                                sharpness, MIN_SHARPNESS)),
                        new Factor("clouds", context),
                        new Factor("pixel", "%.1f m per pixel".formatted(s.metresPerPixel())),
                        new Factor("method", "Local contrast test (CFAR) on the true-colour picture; clouds, wakes and "
                                + "breaking waves left out; not a trained AI model"))),
                RuleBasedDetector.outline(s, blob)), widthM > 0 ? lengthM / widthM : 1);
        return new Candidate(found, v[peak], shape.x(), shape.y(), lengthM);
    }

    private static Candidate warmSpot(Scene s, int[] blob, float[] background, float[] spread, String context) {
        float[] k = s.pixels();
        int peak = peak(blob, k);
        double warmer = k[peak] - background[peak];
        double m = s.metresPerPixel();
        Shape shape = Shape.of(blob, s.width(), i -> Math.max(0, k[i] - background[peak]));
        double lengthM = Math.max(m, Math.sqrt(Math.max(0, Math.pow(shape.length() * m, 2) - THERMAL_BLUR_M * THERMAL_BLUR_M)));
        double widthM = Math.clamp(Math.sqrt(Math.max(0, Math.pow(shape.width() * m, 2) - THERMAL_BLUR_M * THERMAL_BLUR_M)),
                Math.min(m, lengthM), lengthM);
        double confidence = Math.clamp(0.5 + (warmer - MIN_WARMER_K) * 0.03, 0.5, THERMAL_MAX_CONFIDENCE);
        String summary = warmer >= 10
                ? "Very hot spot at sea, %.0f K above the water: a fire, a flare or a large engine".formatted(warmer)
                : "Warm spot at sea, %.1f K above the water: often a ship in the sun or its engine".formatted(warmer);
        Found found = new Found(new AiEngine.Finding("unknown_object", RuleBasedDetector.round(confidence),
                s.lat(shape.y()), s.lon(shape.x()),
                new Explanation(summary, List.of(
                        new Factor("temperature", String.format(Locale.ROOT, "%.1f °C here, %.1f °C in the sea around it (%.0f standard deviations)",
                                k[peak] - 273.15, background[peak] - 273.15, warmer / Math.max(0.1, spread[peak]))),
                        new Factor("size", "About %s after taking off the sensor's 100 m blur; very uncertain".formatted(
                                RuleBasedDetector.size(lengthM, widthM))),
                        new Factor("clouds", context),
                        new Factor("pixel", "%.0f m per pixel, measured at 100 m: a person or a life raft cannot show".formatted(m)),
                        new Factor("method", "Local temperature contrast (CFAR) on Landsat surface temperature; not a trained AI model"))),
                RuleBasedDetector.outline(s, blob)), widthM > 0 ? lengthM / widthM : 1);
        return new Candidate(found, k[peak], shape.x(), shape.y(), lengthM);
    }

    /** Large very bright patches, grown by {@link #CLOUD_BUFFER_M}. */
    private static boolean[] clouds(Scene s, boolean[] sea, double typical) {
        int w = s.width();
        int h = s.height();
        float[] v = s.pixels();
        double m = s.metresPerPixel();
        boolean[] bright = new boolean[w * h];
        for (int i = 0; i < bright.length; i++) {
            bright[i] = v[i] >= CLOUD_RATIO * Math.max(typical, 5);
        }
        int minPixels = (int) Math.ceil(MIN_CLOUD_KM2 * 1e6 / (m * m));
        boolean[] cloud = new boolean[w * h];
        int reach = (int) Math.ceil(CLOUD_BUFFER_M / m);
        // grow on a coarse grid: exact enough for a 500 m margin and fast
        int cell = Math.max(1, reach / 4);
        int cw = Math.ceilDiv(w, cell);
        int ch = Math.ceilDiv(h, cell);
        boolean[] cloudCell = new boolean[cw * ch];
        for (int[] blob : RuleBasedDetector.components(bright, w, h)) {
            if (blob.length >= minPixels) {
                for (int i : blob) {
                    cloudCell[(i / w / cell) * cw + (i % w) / cell] = true;
                }
            }
        }
        int r = Math.ceilDiv(reach, cell);
        boolean[] grown = new boolean[cw * ch];
        for (int cy = 0; cy < ch; cy++) {
            for (int cx = 0; cx < cw; cx++) {
                if (!cloudCell[cy * cw + cx]) {
                    continue;
                }
                for (int dy = -r; dy <= r; dy++) {
                    for (int dx = -r; dx <= r; dx++) {
                        int nx = cx + dx;
                        int ny = cy + dy;
                        if (nx >= 0 && ny >= 0 && nx < cw && ny < ch && dx * dx + dy * dy <= r * r) {
                            grown[ny * cw + nx] = true;
                        }
                    }
                }
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                cloud[y * w + x] = grown[(y / cell) * cw + x / cell];
            }
        }
        return cloud;
    }

    /** The biggest step between neighbouring pixels within 6 pixels of the peak, as a share of the peak's contrast. */
    static double sharpness(Scene s, int peak, double sea) {
        float[] v = s.pixels();
        int w = s.width();
        int px = peak % w;
        int py = peak / w;
        double step = 0;
        for (int y = Math.max(0, py - 6); y <= Math.min(s.height() - 1, py + 6); y++) {
            for (int x = Math.max(0, px - 6); x <= Math.min(w - 1, px + 6); x++) {
                if (x + 1 < w && x + 1 <= px + 6) {
                    step = Math.max(step, Math.abs(v[y * w + x + 1] - v[y * w + x]));
                }
                if (y + 1 < s.height() && y + 1 <= py + 6) {
                    step = Math.max(step, Math.abs(v[(y + 1) * w + x] - v[y * w + x]));
                }
            }
        }
        return step / Math.max(1, v[peak] - sea);
    }

    private static int peak(int[] blob, float[] v) {
        int peak = blob[0];
        for (int i : blob) {
            peak = v[i] > v[peak] ? i : peak;
        }
        return peak;
    }

    /** The middle value of the sea pixels. */
    static double median(float[] v, boolean[] sea) {
        double[] values = new double[v.length];
        int n = 0;
        for (int i = 0; i < v.length; i += 7) { // every 7th pixel is plenty
            if (sea[i]) {
                values[n++] = v[i];
            }
        }
        if (n == 0) {
            return 0;
        }
        double[] some = Arrays.copyOf(values, n);
        Arrays.sort(some);
        return some[n / 2];
    }
}
