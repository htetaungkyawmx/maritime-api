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
 * Finds ships in wide-area radar pictures such as Sentinel-1 (10 m pixels), the way operational ship detection
 * does it: a CFAR (constant false alarm rate) test that compares each pixel with the sea in a ring around it, so
 * that wind, rain and the satellite's viewing angle, which change the sea's brightness across a picture, do not
 * matter. Land and a band along the coast are left out.
 *
 * <p>Bright ships smear into a cross of "sidelobes" in radar pictures; size is measured only on the pixels within
 * 15 dB of the brightest, and the blur of the radar's own resolution is taken off.
 */
final class SarShipDetector {

    /** How many standard deviations above the sea in the ring, in decibels, a ship must be. */
    static final double K_SIGMAS = 5.0;
    /** And at least this many decibels brighter than the sea's mean there. */
    static final double MIN_CONTRAST_DB = 9;
    /** A single pixel is enough only if it is this bright. */
    static final double SINGLE_PIXEL_DB = 15;
    static final double GUARD_M = 300;
    static final double RING_M = 900;
    /** The coastline is known to about 500 m: everything this close to it is left out. */
    static final double COAST_BUFFER_M = 800;
    /** Sentinel-1 IW resolution: even a point looks this big. */
    static final double BLUR_M = 20;
    /** Shorter than this after taking off the blur: too small to tell a boat from a buoy. */
    static final double MIN_VESSEL_M = 15;
    static final int MAX_FINDINGS = 500;
    static final double SMALL_MAX_CONFIDENCE = 0.65;
    /** Pictures with smaller pixels are close-ups, where the general rules work better. */
    static final double MIN_PIXEL_M = 5;
    /** A return this much fainter than a ship close by is that ship's sidelobe, not a ship of its own. */
    static final double SIDELOBE_DB = 13;
    static final double SIDELOBE_REACH_M = 1200;

    private record Candidate(Found found, double peakDb, double x, double y) {
    }

    private SarShipDetector() {
    }

    static List<Found> find(Scene s, LandMask land) {
        int w = s.width();
        int h = s.height();
        float[] v = s.pixels();
        double m = s.metresPerPixel();
        boolean[] sea = seaMask(s, land);
        // decibels, where speckle is close to normal
        float[] db = new float[w * h];
        for (int i = 0; i < db.length; i++) {
            db[i] = sea[i] ? (float) (10 * Math.log10(v[i])) : 0;
        }
        int guard = Math.max(2, (int) Math.round(GUARD_M / m / 2));
        int ring = Math.max(guard + 3, (int) Math.round(RING_M / m / 2));
        Integral sum = new Integral(w, h, i -> sea[i] ? db[i] : 0);
        Integral sq = new Integral(w, h, i -> sea[i] ? (double) db[i] * db[i] : 0);
        Integral count = new Integral(w, h, i -> sea[i] ? 1 : 0);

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
                if (n < 50) {
                    continue;
                }
                double mean = (sum.box(x, y, ring) - sum.box(x, y, guard)) / n;
                double sd = Math.sqrt(Math.max(0.25, (sq.box(x, y, ring) - sq.box(x, y, guard)) / n - mean * mean));
                background[i] = (float) mean;
                spread[i] = (float) sd;
                hit[i] = db[i] >= mean + Math.max(K_SIGMAS * sd, MIN_CONTRAST_DB);
            }
        }

        List<Candidate> candidates = new ArrayList<>();
        for (int[] blob : RuleBasedDetector.components(hit, w, h)) {
            Candidate c = ship(s, blob, db, background, spread, m);
            if (c != null) {
                candidates.add(c);
            }
        }
        // Brightest first; a much fainter return near a kept one is its sidelobe.
        candidates.sort(Comparator.comparingDouble(Candidate::peakDb).reversed());
        List<Candidate> kept = new ArrayList<>();
        double reach = SIDELOBE_REACH_M / m;
        for (Candidate c : candidates) {
            boolean ghost = kept.stream().anyMatch(k -> k.peakDb() - c.peakDb() >= SIDELOBE_DB
                    && Math.hypot(k.x() - c.x(), k.y() - c.y()) <= reach);
            if (!ghost) {
                kept.add(c);
            }
        }
        return kept.stream()
                .map(Candidate::found)
                .sorted(Comparator.comparingDouble((Found f) -> f.finding().confidence()).reversed())
                .limit(MAX_FINDINGS)
                .toList();
    }

    private static Candidate ship(Scene s, int[] blob, float[] db, float[] background, float[] spread, double m) {
        int peak = blob[0];
        for (int i : blob) {
            peak = db[i] > db[peak] ? i : peak;
        }
        double contrast = db[peak] - background[peak];
        if (blob.length < 2 && contrast < SINGLE_PIXEL_DB) {
            return null; // one speckle spike
        }
        double floor = db[peak] - 15;
        int[] core = Arrays.stream(blob).filter(i -> db[i] >= floor).toArray();
        float[] v = s.pixels();
        double sea = Math.pow(10, background[peak] / 10);
        Shape shape = Shape.of(core, s.width(), i -> Math.max(0, v[i] - sea));
        double lengthM = Math.sqrt(Math.max(0, Math.pow(shape.length() * m, 2) - BLUR_M * BLUR_M));
        double widthM = Math.sqrt(Math.max(0, Math.pow(shape.width() * m, 2) - BLUR_M * BLUR_M));
        lengthM = Math.max(lengthM, m);
        widthM = Math.clamp(widthM, Math.min(m, lengthM), lengthM);
        double sigmas = contrast / Math.max(0.5, spread[peak]);
        // 9 dB above the sea is a fair guess, 25 dB is all but certain
        double sure = Math.clamp(0.55 + (contrast - MIN_CONTRAST_DB) * 0.027, 0.55, 0.97);
        boolean vessel = lengthM >= MIN_VESSEL_M;
        String size = RuleBasedDetector.size(lengthM, widthM);
        String summary = vessel
                ? "Bright radar return about %s long at sea: a ship".formatted(size.split(" × ")[0])
                : "Small bright radar return at sea: a small boat, a buoy or another object too small to tell apart";
        // Small returns are mostly boats and buoys: listed, but kept below the usual alert level.
        double confidence = vessel ? sure : Math.min(SMALL_MAX_CONFIDENCE, sure * 0.85);
        Found found = new Found(new AiEngine.Finding(vessel ? "vessel" : "unknown_object", RuleBasedDetector.round(confidence),
                s.lat(shape.y()), s.lon(shape.x()),
                new Explanation(summary, List.of(
                        new Factor("size", "About %s, after taking off the radar's %d m blur".formatted(size, (int) BLUR_M)),
                        new Factor("brightness", String.format(Locale.ROOT, "%.0f dB brighter than the sea around it (%.1f standard deviations)",
                                contrast, sigmas)),
                        new Factor("pixel", "%.1f m per pixel".formatted(m)),
                        new Factor("method", "CFAR ship detection, as used on Sentinel-1 radar; not a trained AI model"))),
                RuleBasedDetector.outline(s, blob)), widthM > 0 ? lengthM / widthM : 1);
        return new Candidate(found, db[peak], shape.x(), shape.y());
    }

    /** Pixels with data, away from land and the coast, and away from the picture's edge. */
    static boolean[] seaMask(Scene s, LandMask land) {
        int w = s.width();
        int h = s.height();
        float[] v = s.pixels();
        double m = s.metresPerPixel();
        int cell = (int) Math.clamp(Math.round(100 / m), 1, 32);
        int cw = Math.ceilDiv(w, cell);
        int ch = Math.ceilDiv(h, cell);
        boolean[] landCell = new boolean[cw * ch];
        for (int cy = 0; cy < ch; cy++) {
            for (int cx = 0; cx < cw; cx++) {
                landCell[cy * cw + cx] = land.isLand(s.lat(Math.min(h - 1, cy * cell + cell / 2.0)),
                        s.lon(Math.min(w - 1, cx * cell + cell / 2.0)));
            }
        }
        int reach = (int) Math.ceil(COAST_BUFFER_M / (cell * m));
        boolean[] nearLand = new boolean[cw * ch];
        for (int cy = 0; cy < ch; cy++) {
            for (int cx = 0; cx < cw; cx++) {
                if (!landCell[cy * cw + cx]) {
                    continue;
                }
                for (int dy = -reach; dy <= reach; dy++) {
                    for (int dx = -reach; dx <= reach; dx++) {
                        int nx = cx + dx;
                        int ny = cy + dy;
                        if (nx >= 0 && ny >= 0 && nx < cw && ny < ch && dx * dx + dy * dy <= reach * reach) {
                            nearLand[ny * cw + nx] = true;
                        }
                    }
                }
            }
        }
        boolean[] sea = new boolean[w * h];
        for (int y = 2; y < h - 2; y++) {
            for (int x = 2; x < w - 2; x++) {
                int i = y * w + x;
                sea[i] = v[i] > 0 && Float.isFinite(v[i]) && !nearLand[(y / cell) * cw + x / cell];
            }
        }
        return sea;
    }

    /** Sums over squares in constant time. */
    private static final class Integral {
        private final double[] s;
        private final int w;
        private final int h;

        Integral(int w, int h, java.util.function.IntToDoubleFunction value) {
            this.w = w;
            this.h = h;
            s = new double[(w + 1) * (h + 1)];
            for (int y = 0; y < h; y++) {
                double row = 0;
                for (int x = 0; x < w; x++) {
                    row += value.applyAsDouble(y * w + x);
                    s[(y + 1) * (w + 1) + x + 1] = s[y * (w + 1) + x + 1] + row;
                }
            }
        }

        /** Sum over the square of half-size r around x, y, cut at the picture's edge. */
        double box(int x, int y, int r) {
            int x0 = Math.max(0, x - r);
            int y0 = Math.max(0, y - r);
            int x1 = Math.min(w, x + r + 1);
            int y1 = Math.min(h, y + r + 1);
            return s[y1 * (w + 1) + x1] - s[y0 * (w + 1) + x1] - s[y1 * (w + 1) + x0] + s[y0 * (w + 1) + x0];
        }
    }
}
