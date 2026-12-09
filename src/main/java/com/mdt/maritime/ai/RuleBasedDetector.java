package com.mdt.maritime.ai;

import com.mdt.maritime.ai.Explanation.Factor;
import com.mdt.maritime.common.LandMask;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Finds objects in a radar picture of the sea with simple rules, the way classic ship detection works:
 * anything much brighter than the water around it is an object, and a large patch much darker than the water is
 * a possible oil slick. What kind of object it is gets guessed from its length and width.
 *
 * <p>This is not a trained AI model. The rules and thresholds are reasonable first guesses, not tuned on real data.
 */
final class RuleBasedDetector {

    /** How many robust standard deviations above the sea an object must be. */
    private static final double BRIGHT_SIGMAS = 8;
    /** An object's brightest pixel must be at least this many times the sea. */
    private static final double MIN_CONTRAST = 4;
    /** How many robust standard deviations below the sea a slick must be. */
    private static final double DARK_SIGMAS = 5;
    private static final double MIN_SLICK_M2 = 20_000;
    private static final int MAX_FINDINGS = 50;
    /** Below this many metres per pixel, small objects are a few pixels and their shape can be measured. */
    private static final double FINE_PIXEL_M = 5;

    private RuleBasedDetector() {
    }

    /** One band of brightness values, north up, with the picture's corners on the map. 0 or NaN means no data. */
    record Scene(float[] pixels, int width, int height, double minLon, double minLat, double maxLon, double maxLat) {

        double metresPerPixel() {
            double midLat = Math.toRadians((minLat + maxLat) / 2);
            double x = (maxLon - minLon) * 111_195 * Math.cos(midLat) / width;
            double y = (maxLat - minLat) * 111_195 / height;
            return Math.sqrt(x * y);
        }

        double lon(double x) {
            return minLon + (x + 0.5) / width * (maxLon - minLon);
        }

        double lat(double y) {
            return maxLat - (y + 0.5) / height * (maxLat - minLat);
        }
    }

    /** @param aspect length divided by width, for comparing shapes with reference pictures */
    record Found(AiEngine.Finding finding, double aspect) {
    }

    static List<Found> find(Scene s, LandMask land) {
        int w = s.width();
        int h = s.height();
        float[] v = s.pixels();
        boolean[] valid = new boolean[w * h];
        for (int i = 0; i < v.length; i++) {
            valid[i] = v[i] > 0 && Float.isFinite(v[i]);
        }
        boolean[] sea = seaMask(s, land, valid);
        float[] mean3 = boxMean(v, valid, w, h, 1);
        float[] mean9 = boxMean(v, valid, w, h, 4);
        double[] stats3 = robustStats(mean3, sea);
        double[] stats9 = robustStats(mean9, sea);
        if (stats3 == null || stats9 == null) {
            return List.of(); // no open water in the picture
        }
        double m = s.metresPerPixel();
        List<Found> found = new ArrayList<>();

        boolean[] bright = new boolean[w * h];
        for (int i = 0; i < bright.length; i++) {
            bright[i] = sea[i] && mean3[i] > stats3[0] + BRIGHT_SIGMAS * stats3[1];
        }
        for (int[] blob : components(bright, w, h)) {
            Found f = brightObject(s, blob, mean3, stats3, m);
            if (f != null) {
                found.add(f);
            }
        }

        found.addAll(slicks(s, sea, mean9, stats9));
        return found.stream()
                .sorted(Comparator.comparingDouble((Found f) -> f.finding().confidence()).reversed())
                .limit(MAX_FINDINGS)
                .toList();
    }

    /** Only the dark, smooth patches that may be oil. */
    static List<Found> slicks(Scene s, LandMask land) {
        boolean[] valid = new boolean[s.pixels().length];
        for (int i = 0; i < valid.length; i++) {
            valid[i] = s.pixels()[i] > 0 && Float.isFinite(s.pixels()[i]);
        }
        boolean[] sea = seaMask(s, land, valid);
        float[] mean9 = boxMean(s.pixels(), valid, s.width(), s.height(), 4);
        double[] stats9 = robustStats(mean9, sea);
        return stats9 == null ? List.of() : slicks(s, sea, mean9, stats9);
    }

    private static List<Found> slicks(Scene s, boolean[] sea, float[] mean9, double[] stats9) {
        int w = s.width();
        int h = s.height();
        double m = s.metresPerPixel();
        boolean[] dark = new boolean[w * h];
        for (int i = 0; i < dark.length; i++) {
            dark[i] = sea[i] && mean9[i] < stats9[0] - DARK_SIGMAS * stats9[1];
        }
        List<Found> found = new ArrayList<>();
        for (int[] patch : components(dark, w, h)) {
            if (patch.length * m * m >= MIN_SLICK_M2) {
                found.add(slick(s, patch, stats9, m));
            }
        }
        return found;
    }

    /**
     * The length ÷ width of the main object in a close-up reference picture: the biggest patch that stands out
     * from the picture's border, brighter or darker. Null if nothing stands out.
     */
    static Double mainObjectAspect(float[] v, int w, int h) {
        List<Float> border = new ArrayList<>();
        for (int x = 0; x < w; x++) {
            border.add(v[x]);
            border.add(v[(h - 1) * w + x]);
        }
        for (int y = 0; y < h; y++) {
            border.add(v[y * w]);
            border.add(v[y * w + w - 1]);
        }
        border.sort(null);
        double median = border.get(border.size() / 2);
        double spread = Math.max(1e-6, Math.abs(border.get((int) (border.size() * 0.84)) - median));
        boolean[] stands = new boolean[w * h];
        for (int i = 0; i < stands.length; i++) {
            stands[i] = Math.abs(v[i] - median) > 3 * spread + 0.05 * Math.abs(median);
        }
        int[] biggest = components(stands, w, h).stream().max(Comparator.comparingInt(c -> c.length)).orElse(null);
        if (biggest == null || biggest.length < 4) {
            return null;
        }
        Shape shape = Shape.of(biggest, w, i -> 1);
        return shape.length() / shape.width();
    }

    private record Kind(String label, double fit, String summary) {
    }

    private static Kind classify(double lengthM, double widthM, double aspect, double m) {
        String size = size(lengthM, widthM);
        if (m > FINE_PIXEL_M && lengthM < 4 * m) {
            return new Kind("unknown_object", 0.75,
                    "Bright object about %s; at %.0f m per pixel it is too small to tell what it is".formatted(size, m));
        }
        if (lengthM <= 8 && aspect < 2.5) {
            return new Kind("life_raft", 1.0, "Small bright object about %s, the size of a life raft".formatted(size));
        }
        if (lengthM <= 20 && aspect >= 2.5) {
            return new Kind("container", 0.9, "Long, narrow object about %s, the size of a shipping container".formatted(size));
        }
        if (lengthM <= 25 && aspect < 2.5) {
            return new Kind("capsized_boat", 0.8,
                    "Boat-sized object about %s, too short and broad for a ship under way: possibly a capsized or drifting boat".formatted(size));
        }
        if (lengthM > 25 && aspect >= 3) {
            return new Kind("vessel", 0.9, "Ship-shaped object about %s".formatted(size));
        }
        return new Kind("unknown_object", 0.75, "Bright object about %s that matches none of the known shapes".formatted(size));
    }

    private static Found brightObject(Scene s, int[] blob, float[] mean3, double[] stats, double m) {
        float[] v = s.pixels();
        double background = stats[0];
        int peakAt = blob[0];
        double peakMean = 0;
        for (int i : blob) {
            peakAt = v[i] > v[peakAt] ? i : peakAt;
            peakMean = Math.max(peakMean, mean3[i]);
        }
        double contrast = v[peakAt] / background;
        if (contrast < MIN_CONTRAST) {
            return null;
        }
        // Measure the object on the pixels at least half as bright as its peak, not on the smoothed blob.
        double half = background + 0.5 * (v[peakAt] - background);
        int[] core = Arrays.stream(blob).filter(i -> v[i] >= half).toArray();
        Shape shape = Shape.of(core, s.width(), i -> Math.max(0, v[i] - background));
        double lengthM = shape.length() * m;
        double widthM = shape.width() * m;
        double aspect = lengthM / widthM;
        Kind kind = classify(lengthM, widthM, aspect, m);
        double sigmas = (peakMean - stats[0]) / stats[1];
        double confidence = round(kind.fit() * Math.clamp(0.6 + 0.03 * (sigmas - BRIGHT_SIGMAS), 0.6, 0.97));

        return new Found(new AiEngine.Finding(kind.label(), confidence, s.lat(shape.y()), s.lon(shape.x()),
                new Explanation(kind.summary(), List.of(
                        new Factor("size", size(lengthM, widthM) + " (length ÷ width %.1f)".formatted(aspect)),
                        new Factor("brightness", "%.0f× brighter than the sea around it".formatted(contrast)),
                        new Factor("pixel", "%.1f m per pixel".formatted(m)),
                        new Factor("method", "Rule-based guess from brightness, size and shape; not a trained AI model"))),
                outline(s, blob)), aspect);
    }

    private static Found slick(Scene s, int[] patch, double[] stats, double m) {
        float[] v = s.pixels();
        double sum = 0;
        int counted = 0;
        for (int i : patch) {
            if (v[i] > 0) {
                sum += v[i];
                counted++;
            }
        }
        double darkness = 1 - sum / Math.max(1, counted) / stats[0];
        Shape shape = Shape.of(patch, s.width(), i -> 1);
        double lengthM = shape.length() * m;
        double widthM = shape.width() * m;
        double areaKm2 = patch.length * m * m / 1e6;
        boolean elongated = lengthM / widthM >= 2;
        double confidence = round(Math.clamp(0.45 + 0.5 * darkness, 0.5, 0.9) * (elongated ? 1 : 0.85));
        return new Found(new AiEngine.Finding("oil_spill", confidence, s.lat(shape.y()), s.lon(shape.x()),
                new Explanation(String.format(Locale.ROOT,
                        "Dark, smooth patch of %.2f km², %.0f%% darker than the sea around it: oil calms the waves and "
                                + "looks like this. Calm water in low wind can look the same", areaKm2, darkness * 100), List.of(
                        new Factor("size", size(lengthM, widthM) + String.format(Locale.ROOT, ", %.2f km²", areaKm2)),
                        new Factor("darkness", "%.0f%% darker than the sea around it".formatted(darkness * 100)),
                        new Factor("shape", elongated ? "Long and thin, like a slick spread by wind and current" : "Rounded"),
                        new Factor("pixel", "%.1f m per pixel".formatted(m)),
                        new Factor("method", "Rule-based guess from darkness and size; not a trained AI model"))),
                outline(s, patch)), lengthM / widthM);
    }

    static String size(double lengthM, double widthM) {
        return lengthM < 1000
                ? String.format(Locale.ROOT, "%.0f m × %.0f m", lengthM, widthM)
                : String.format(Locale.ROOT, "%.1f km × %.1f km", lengthM / 1000, widthM / 1000);
    }

    /** Centre, length and width of a set of pixels, from their spread along the main axes. */
    record Shape(double x, double y, double length, double width) {

        static Shape of(int[] pixels, int w, java.util.function.IntToDoubleFunction weight) {
            double total = 0;
            double sx = 0;
            double sy = 0;
            for (int i : pixels) {
                double wt = weight.applyAsDouble(i);
                total += wt;
                sx += wt * (i % w);
                sy += wt * (i / w);
            }
            double cx = total > 0 ? sx / total : pixels[0] % w;
            double cy = total > 0 ? sy / total : pixels[0] / w;
            double mx = 0;
            double my = 0;
            for (int i : pixels) {
                mx += i % w;
                my += i / w;
            }
            mx /= pixels.length;
            my /= pixels.length;
            double xx = 0;
            double yy = 0;
            double xy = 0;
            for (int i : pixels) {
                double dx = i % w - mx;
                double dy = i / w - my;
                xx += dx * dx;
                yy += dy * dy;
                xy += dx * dy;
            }
            xx /= pixels.length;
            yy /= pixels.length;
            xy /= pixels.length;
            double mid = (xx + yy) / 2;
            double spread = Math.sqrt(Math.pow((xx - yy) / 2, 2) + xy * xy);
            // A bar n pixels long has variance (n² - 1) / 12 along it, so n = sqrt(12 variance + 1).
            return new Shape(cx, cy, Math.sqrt(12 * (mid + spread) + 1), Math.sqrt(12 * Math.max(0, mid - spread) + 1));
        }
    }

    /** Land, and the edge of the picture, are left out: coasts and harbours are bright in radar too. */
    private static boolean[] seaMask(Scene s, LandMask land, boolean[] valid) {
        int w = s.width();
        int h = s.height();
        int cell = (int) Math.clamp(Math.round(150 / s.metresPerPixel()), 1, 32);
        int cw = Math.ceilDiv(w, cell);
        int ch = Math.ceilDiv(h, cell);
        boolean[] landCell = new boolean[cw * ch];
        for (int cy = 0; cy < ch; cy++) {
            for (int cx = 0; cx < cw; cx++) {
                landCell[cy * cw + cx] = land.isLand(s.lat(Math.min(h - 1, cy * cell + cell / 2.0)),
                        s.lon(Math.min(w - 1, cx * cell + cell / 2.0)));
            }
        }
        boolean[] sea = new boolean[w * h];
        for (int y = 2; y < h - 2; y++) {
            for (int x = 2; x < w - 2; x++) {
                int cx = x / cell;
                int cy = y / cell;
                boolean nearLand = false;
                for (int dy = -1; dy <= 1 && !nearLand; dy++) {
                    for (int dx = -1; dx <= 1 && !nearLand; dx++) {
                        int nx = cx + dx;
                        int ny = cy + dy;
                        nearLand = nx >= 0 && ny >= 0 && nx < cw && ny < ch && landCell[ny * cw + nx];
                    }
                }
                sea[y * w + x] = valid[y * w + x] && !nearLand;
            }
        }
        return sea;
    }

    /** Average over a (2r+1)² square, counting only pixels with data. */
    private static float[] boxMean(float[] v, boolean[] valid, int w, int h, int r) {
        float[] rowSum = new float[w * h];
        float[] rowCount = new float[w * h];
        for (int y = 0; y < h; y++) {
            double sum = 0;
            int count = 0;
            for (int x = -r; x < w; x++) {
                int in = x + r;
                if (in < w && valid[y * w + in]) {
                    sum += v[y * w + in];
                    count++;
                }
                int out = x - r - 1;
                if (out >= 0 && valid[y * w + out]) {
                    sum -= v[y * w + out];
                    count--;
                }
                if (x >= 0) {
                    rowSum[y * w + x] = (float) sum;
                    rowCount[y * w + x] = count;
                }
            }
        }
        float[] mean = new float[w * h];
        for (int x = 0; x < w; x++) {
            double sum = 0;
            double count = 0;
            for (int y = -r; y < h; y++) {
                int in = y + r;
                if (in < h) {
                    sum += rowSum[in * w + x];
                    count += rowCount[in * w + x];
                }
                int out = y - r - 1;
                if (out >= 0) {
                    sum -= rowSum[out * w + x];
                    count -= rowCount[out * w + x];
                }
                if (y >= 0) {
                    mean[y * w + x] = count > 0.5 ? (float) (sum / count) : Float.NaN;
                }
            }
        }
        return mean;
    }

    /** Median and robust standard deviation (from the median absolute deviation), or null without sea. */
    private static double[] robustStats(float[] values, boolean[] sea) {
        int seaCount = 0;
        for (boolean b : sea) {
            seaCount += b ? 1 : 0;
        }
        if (seaCount < 100) {
            return null;
        }
        int step = Math.max(1, seaCount / 400_000);
        float[] sample = new float[seaCount / step + 1];
        int n = 0;
        int seen = 0;
        for (int i = 0; i < values.length; i++) {
            if (sea[i] && seen++ % step == 0 && Float.isFinite(values[i])) {
                sample[n++] = values[i];
            }
        }
        sample = Arrays.copyOf(sample, n);
        Arrays.sort(sample);
        double median = sample[n / 2];
        float[] deviation = new float[n];
        for (int i = 0; i < n; i++) {
            deviation[i] = (float) Math.abs(sample[i] - median);
        }
        Arrays.sort(deviation);
        return new double[] {median, Math.max(1e-6, 1.4826 * deviation[n / 2])};
    }

    /** Groups touching pixels (including diagonally). */
    static List<int[]> components(boolean[] mask, int w, int h) {
        boolean[] seen = new boolean[mask.length];
        int[] stack = new int[1024];
        List<int[]> groups = new ArrayList<>();
        for (int start = 0; start < mask.length; start++) {
            if (!mask[start] || seen[start]) {
                continue;
            }
            int[] members = new int[16];
            int count = 0;
            int top = 0;
            stack[top++] = start;
            seen[start] = true;
            while (top > 0) {
                int i = stack[--top];
                if (count == members.length) {
                    members = Arrays.copyOf(members, count * 2);
                }
                members[count++] = i;
                int x = i % w;
                int y = i / w;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        int ny = y + dy;
                        int j = ny * w + nx;
                        if (nx >= 0 && ny >= 0 && nx < w && ny < h && mask[j] && !seen[j]) {
                            seen[j] = true;
                            if (top == stack.length) {
                                stack = Arrays.copyOf(stack, top * 2);
                            }
                            stack[top++] = j;
                        }
                    }
                }
            }
            groups.add(Arrays.copyOf(members, count));
        }
        return groups;
    }

    /** The convex outline of the pixels, as [lon, lat] corners. */
    static List<List<Double>> outline(Scene s, int[] pixels) {
        int w = s.width();
        long[] corners = new long[pixels.length * 4];
        int n = 0;
        for (int i : pixels) {
            int x = i % w;
            int y = i / w;
            for (int c = 0; c < 4; c++) {
                corners[n++] = pack(x + (c & 1), y + (c >> 1));
            }
        }
        long[] sorted = Arrays.stream(corners, 0, n).distinct().sorted().toArray();
        long[] hull = new long[sorted.length * 2];
        int k = 0;
        for (long p : sorted) { // lower half
            while (k >= 2 && cross(hull[k - 2], hull[k - 1], p) <= 0) {
                k--;
            }
            hull[k++] = p;
        }
        for (int i = sorted.length - 2, lower = k + 1; i >= 0; i--) { // upper half
            while (k >= lower && cross(hull[k - 2], hull[k - 1], sorted[i]) <= 0) {
                k--;
            }
            hull[k++] = sorted[i];
        }
        List<List<Double>> out = new ArrayList<>();
        for (int i = 0; i < k; i++) { // the last point repeats the first, closing the ring as GeoJSON wants
            double x = (int) (hull[i] >> 32) - 0.5;
            double y = (int) hull[i] - 0.5;
            out.add(List.of(round6(s.lon(x)), round6(s.lat(y))));
        }
        return out;
    }

    private static long pack(int x, int y) {
        return ((long) x << 32) | (y & 0xffffffffL);
    }

    private static long cross(long o, long a, long b) {
        long ox = o >> 32;
        long oy = (int) o;
        return ((a >> 32) - ox) * ((int) b - oy) - ((int) a - oy) * ((b >> 32) - ox);
    }

    static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static double round6(double v) {
        return Math.round(v * 1e6) / 1e6;
    }
}
