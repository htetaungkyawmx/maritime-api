package com.mdt.maritime.ai;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.Sensor;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Finds what an operator describes in words or shows in example pictures, with RemoteCLIP and no retraining.
 *
 * <p>The sea part of the picture is cut into overlapping square tiles, plus one tile around each object the rules
 * found. Each tile is compared with the description and with ordinary scenes (open sea, waves, clouds, land...):
 * the share the description gets among them is the confidence, and the runners-up go into the explanation. Example
 * pictures are compared the same way with the usual look of this picture.
 */
final class VisualSearch {

    /** Tile side in pixels of the picture as read; about 1 km on 10 m pixels, 50 m on 0.5 m pixels. */
    static final int TILE = 96;
    static final int MAX_TILES = 2500;
    static final int MAX_SIDE = 4096;
    static final int MAX_RESULTS = 30;
    /** The description must win against the ordinary scenes, not just come close. */
    static final double MIN_SHARE = 0.5;
    /**
     * How far a square must stand out from the other squares of the same picture, in robust standard deviations.
     * Among a few thousand squares of plain sea the most unusual one reaches about 3.5 by chance.
     */
    static final double MIN_STANDOUT = 4;
    /**
     * Where the detectors already found an object, less is needed: two independent signals agree. This is what lets
     * "a ship" find ships in a busy strait, where ships are too common for any one of them to stand out.
     */
    static final double CONFIRM_STANDOUT = 2;
    /** CLIP's own scale for turning similarities into shares. */
    static final double LOGIT_SCALE = 100;
    /** How sharply a small lead in similarity to the examples becomes confidence. */
    static final double EXAMPLE_SHARPNESS = 30;
    private static final double METRES_PER_DEGREE = 111_195;
    /** A thing must cover this many pixels end to end to be seen at all. */
    static final double MIN_PIXELS = 2;
    /**
     * The largest size, in metres, of things a description may name. Anything smaller than {@link #MIN_PIXELS} pixels
     * cannot be seen, so a search for it can only return false alarms: on 10 m pictures of the Singapore Strait, "an
     * orange life raft" was found on two ships and on open water.
     */
    static final Map<String, Double> MAX_SIZE_M = Map.ofEntries(
            Map.entry("person", 2.0), Map.entry("people", 2.0), Map.entry("persons", 2.0), Map.entry("swimmer", 2.0),
            Map.entry("survivor", 2.0), Map.entry("survivors", 2.0), Map.entry("man", 2.0), Map.entry("woman", 2.0),
            Map.entry("child", 2.0), Map.entry("diver", 2.0), Map.entry("lifebuoy", 2.0), Map.entry("buoy", 5.0),
            Map.entry("raft", 6.0), Map.entry("rafts", 6.0), Map.entry("liferaft", 6.0), Map.entry("dinghy", 6.0),
            Map.entry("kayak", 6.0), Map.entry("crocodile", 6.0), Map.entry("shark", 8.0), Map.entry("lifeboat", 10.0),
            Map.entry("container", 12.2), Map.entry("containers", 12.2));

    /** The thing a description names and the largest it can be. */
    record Thing(String word, double maxM) {
    }

    /** Ordinary scenes a tile is more likely to show than the thing searched for. */
    static final List<String> SCENES = List.of(
            "open sea water", "sea waves with white foam", "the wake of a ship on the sea", "clouds over the sea",
            "land with fields or buildings", "a coastline with a beach", "a harbour with docks", "a large ship at sea",
            "a small boat at sea", "an oil slick on the sea");

    /** Words that mean the same kind of thing, so "boat" does not compete with "a small boat at sea". */
    private static final List<Set<String>> KINDS = List.of(
            Set.of("ship", "ships", "boat", "boats", "vessel", "vessels", "tanker", "cargo", "fishing", "yacht", "ferry", "barge"),
            Set.of("oil", "slick", "spill", "pollution"),
            Set.of("cloud", "clouds", "fog"),
            Set.of("wake", "wakes"),
            Set.of("harbour", "harbor", "port", "dock", "docks", "pier"),
            Set.of("land", "island", "fields", "buildings"),
            Set.of("coast", "coastline", "beach", "shore"),
            Set.of("wave", "waves", "foam"));

    private VisualSearch() {
    }

    record Tile(int x, int y, int size) {
        double cx() {
            return x + size / 2.0;
        }

        double cy() {
            return y + size / 2.0;
        }
    }

    private record Scored(Tile tile, double share, String why, Found confirms) {
    }

    /**
     * The thing a description names, if its size is known: its last word that names something, so "a ship's life
     * raft" is a raft and "a life raft near a ship" is a ship, of any size.
     */
    static Optional<Thing> thing(String text) {
        Thing thing = null;
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
            if (MAX_SIZE_M.containsKey(w)) {
                thing = new Thing(w, MAX_SIZE_M.get(w));
            } else if (RuleBasedAiEngine.names(w)) {
                thing = null;
            }
        }
        return Optional.ofNullable(thing);
    }

    /** Stops a search for something too small for these pixels, which could only return false alarms. */
    static void requireVisible(String text, double metresPerPixel) {
        if (text == null) {
            return;
        }
        thing(text).filter(t -> t.maxM() < MIN_PIXELS * metresPerPixel).ifPresent(t -> {
            throw new IllegalArgumentException(String.format(Locale.ROOT,
                    "\"%s\" cannot be seen in this picture: a %s is at most %s m across, less than two of its %s m pixels "
                            + "as searched, so any result would be a false alarm. Search a picture with pixels of %s m or "
                            + "finer, or a smaller part of a large one.",
                    text, t.word(), metres(t.maxM()), metres(metresPerPixel), metres(t.maxM() / MIN_PIXELS)));
        });
    }

    private static String metres(double m) {
        return m >= 3 || m == Math.rint(m) ? String.format(Locale.ROOT, "%.0f", m) : String.format(Locale.ROOT, "%.1f", m);
    }

    /** Length of an object from its outline of [lon, lat]: the longest distance between two of its corners. */
    static double lengthM(AiEngine.Finding f) {
        List<List<Double>> o = f.outline();
        double longest = 0;
        if (o == null) {
            return longest;
        }
        for (int i = 0; i < o.size(); i++) {
            for (int j = i + 1; j < o.size(); j++) {
                double dy = (o.get(i).get(1) - o.get(j).get(1)) * METRES_PER_DEGREE;
                double dx = (o.get(i).get(0) - o.get(j).get(0)) * METRES_PER_DEGREE * Math.cos(Math.toRadians(o.get(i).get(1)));
                longest = Math.max(longest, Math.hypot(dx, dy));
            }
        }
        return longest;
    }

    /**
     * @param rgb        the picture as 8-bit RGB, covering the image's bounds
     * @param candidates objects the rules found, each given its own tile
     * @param references example pictures as RGB; may be empty when text is given
     */
    static List<AiEngine.Finding> run(ClipClient clip, String model, BufferedImage rgb, SatelliteImage image,
                                      LandMask land, List<Found> candidates, String text, List<BufferedImage> references) {
        long started = System.nanoTime();
        Geo geo = new Geo(image, rgb.getWidth(), rgb.getHeight());
        requireVisible(text, geo.metresPerPixel());
        // the detectors measured each object: one far larger than the thing described is not it, however alike
        double largest = text == null ? Double.MAX_VALUE
                : thing(text).map(t -> t.maxM() + MIN_PIXELS * geo.metresPerPixel()).orElse(Double.MAX_VALUE);
        List<Tile> tiles = tiles(rgb, geo, land, candidates);
        if (tiles.isEmpty()) {
            return List.of();
        }
        float[][] seen = clip.images(tiles.stream().map(t -> crop(rgb, t)).toList());

        double[] fromText = null;
        double[] textOdds = null;
        String[][] runnersUp = null;
        if (text != null) {
            List<String> scenes = scenesBesides(text);
            List<String> prompts = new ArrayList<>(prompts(text));
            scenes.forEach(s -> prompts.addAll(prompts(s)));
            float[][] v = clip.text(prompts);
            int per = prompts(text).size();
            float[][] classes = new float[scenes.size() + 1][];
            for (int c = 0; c < classes.length; c++) {
                classes[c] = ClipClient.mean(Arrays.copyOfRange(v, c * per, (c + 1) * per));
            }
            fromText = new double[tiles.size()];
            textOdds = new double[tiles.size()];
            runnersUp = new String[tiles.size()][];
            for (int t = 0; t < tiles.size(); t++) {
                double[] share = softmax(seen[t], classes);
                fromText[t] = share[0];
                textOdds[t] = logOdds(seen[t], classes);
                runnersUp[t] = runnersUp(share, scenes);
            }
        }

        double[] toExamples = null;
        double[] toUsual = null;
        double[] lead = null;
        if (!references.isEmpty()) {
            float[] examples = ClipClient.mean(clip.images(references));
            float[] usual = ClipClient.mean(seen);
            toExamples = new double[tiles.size()];
            toUsual = new double[tiles.size()];
            lead = new double[tiles.size()];
            for (int t = 0; t < tiles.size(); t++) {
                toExamples[t] = ClipClient.dot(seen[t], examples);
                toUsual[t] = ClipClient.dot(seen[t], usual);
                lead[t] = toExamples[t] - toUsual[t];
            }
        }

        // What counts is how much a square stands out from the rest of this picture: on radar, for example, every
        // square looks "more like a ship than open sea" to a model that learnt from photos
        double[] standout = new double[tiles.size()];
        double[] fromText2 = textOdds == null ? null : standouts(textOdds);
        double[] fromExamples = lead == null ? null : standouts(lead);
        for (int t = 0; t < tiles.size(); t++) {
            standout[t] = fromText2 != null && fromExamples != null ? (fromText2[t] + fromExamples[t]) / 2
                    : fromText2 != null ? fromText2[t] : fromExamples[t];
        }

        int firstCandidate = tiles.size() - candidates.size();
        List<double[]> tooBig = candidates.stream().filter(c -> lengthM(c.finding()) > largest)
                .map(c -> new double[] {geo.x(c.finding().lon()), geo.y(c.finding().lat())}).toList();
        List<Scored> scored = new ArrayList<>();
        for (int t = 0; t < tiles.size(); t++) {
            Found confirms = t >= firstCandidate ? candidates.get(t - firstCandidate) : null;
            if (confirms != null && lengthM(confirms.finding()) > largest) {
                continue;
            }
            Tile tile = tiles.get(t);
            if (confirms == null && tooBig.stream().anyMatch(c -> c[0] >= tile.x() && c[0] < tile.x() + tile.size()
                    && c[1] >= tile.y() && c[1] < tile.y() + tile.size())) {
                // the square holds an object the detectors measured as too big: that is what looks alike
                continue;
            }
            double needed = confirms != null ? CONFIRM_STANDOUT : MIN_STANDOUT;
            if (standout[t] < needed || fromText != null && fromText[t] < MIN_SHARE) {
                continue;
            }
            List<String> why = new ArrayList<>();
            if (confirms != null) {
                why.add("The detectors found an object here (%s, %.0f%%) and RemoteCLIP agrees".formatted(
                        confirms.finding().label().replace('_', ' '), 100 * confirms.finding().confidence()));
            }
            int below = 0;
            for (double other : standout) {
                below += other < standout[t] ? 1 : 0;
            }
            why.add(String.format(Locale.ROOT, "Stands out: more like %s than %d of the %d squares of this picture "
                    + "(%.1f times the usual spread)", text != null ? "\"" + text + "\"" : "the examples", below, tiles.size(), standout[t]));
            if (fromText != null) {
                why.add(String.format(Locale.ROOT, "more like \"%s\" (%.0f%%) than %s", text, 100 * fromText[t],
                        String.join(" or ", runnersUp[t])));
            }
            if (lead != null) {
                why.add(String.format(Locale.ROOT,
                        "closer to the example picture%s (similarity %.2f) than to the usual look of this picture (%.2f)",
                        references.size() > 1 ? "s" : "", toExamples[t], toUsual[t]));
            }
            double confidence = Math.clamp(0.5 + 0.1 * (standout[t] - needed), 0.5, 0.95);
            if (confirms != null) {
                // the two agree: at least as sure as the detector was
                confidence = Math.max(confidence, Math.min(0.95, confirms.finding().confidence()));
            }
            if (fromText != null) {
                confidence = Math.min(confidence, fromText[t]);
            }
            scored.add(new Scored(tiles.get(t), confidence, String.join("; ", why), confirms));
        }
        scored.sort(Comparator.comparingDouble(Scored::share).reversed());

        double seconds = (System.nanoTime() - started) / 1e9;
        String label = text == null ? "unknown_object" : RuleBasedAiEngine.labelFor(text);
        boolean radar = image.getSensor() == Sensor.SAR;
        List<AiEngine.Finding> found = new ArrayList<>();
        List<Tile> kept = new ArrayList<>();
        for (Scored s : scored) {
            if (found.size() == MAX_RESULTS) {
                break;
            }
            if (kept.stream().anyMatch(k -> Math.hypot(k.cx() - s.tile().cx(), k.cy() - s.tile().cy()) < TILE)) {
                continue;
            }
            kept.add(s.tile());
            found.add(finding(s, label, text, references.size(), geo, tiles.size(), seconds, model, radar));
        }
        return found;
    }

    private static AiEngine.Finding finding(Scored s, String label, String text, int examples, Geo geo, int checked,
                                            double seconds, String model, boolean radar) {
        Tile t = s.tile();
        double confidence = Math.round(Math.min(0.97, s.share()) * 1000) / 1000.0;
        String what = text != null ? "\"" + text + "\"" : examples > 1 ? "the example pictures" : "the example picture";
        List<Explanation.Factor> factors = new ArrayList<>();
        factors.add(new Explanation.Factor("match", s.why()));
        factors.add(new Explanation.Factor("tile", String.format(Locale.ROOT,
                "Judged on a %.0f × %.0f m square around this point; %d squares of sea checked in %.0f s",
                t.size() * geo.metresPerPixel(), t.size() * geo.metresPerPixel(), checked, seconds)));
        factors.add(new Explanation.Factor("model", model + ", used as it is: nothing was retrained for this search"));
        if (radar) {
            factors.add(new Explanation.Factor("caution",
                    "Radar picture: RemoteCLIP learnt mostly from ordinary photos, so check the close-up before acting"));
        }
        if (geo.metresPerPixel() > 3) {
            factors.add(new Explanation.Factor("detail", String.format(Locale.ROOT,
                    "Pixels are %.0f m: anything under %.0f m across, such as a person, a life raft or a container, "
                            + "cannot be seen", geo.metresPerPixel(), MIN_PIXELS * geo.metresPerPixel())));
        }
        List<List<Double>> outline = List.of(geo.lonLat(t.x(), t.y()), geo.lonLat(t.x() + t.size(), t.y()),
                geo.lonLat(t.x() + t.size(), t.y() + t.size()), geo.lonLat(t.x(), t.y() + t.size()), geo.lonLat(t.x(), t.y()));
        Explanation explanation = new Explanation(String.format(Locale.ROOT, "Looks like %s (%.0f%%)", what, 100 * confidence), factors);
        if (s.confirms() != null) {
            // the detector knows exactly where the object is and how big: keep its point and outline, add its reasons
            AiEngine.Finding d = s.confirms().finding();
            factors.addAll(d.explanation().factors().stream().filter(f -> !f.name().equals("method")).toList());
            return new AiEngine.Finding(label, confidence, d.lat(), d.lon(), explanation, d.outline(), model);
        }
        List<Double> centre = geo.lonLat(t.cx(), t.cy());
        return new AiEngine.Finding(label, confidence, centre.get(1), centre.get(0), explanation, outline, model);
    }

    /** Overlapping tiles over the sea, then one centred on each object found; land and empty edges left out. */
    static List<Tile> tiles(BufferedImage rgb, Geo geo, LandMask land, List<Found> candidates) {
        int w = rgb.getWidth();
        int h = rgb.getHeight();
        int size = Math.min(TILE, Math.min(w, h));
        int step = size / 2;
        while ((long) (w / step + 1) * (h / step + 1) > MAX_TILES) {
            step += size / 4;
        }
        List<Tile> tiles = new ArrayList<>();
        for (int y = 0; y + size <= h; y += step) {
            for (int x = 0; x + size <= w; x += step) {
                Tile t = new Tile(x, y, size);
                if (isSea(t, geo, land) && !isEmpty(rgb, t)) {
                    tiles.add(t);
                }
            }
        }
        for (Found f : candidates) {
            double cx = geo.x(f.finding().lon());
            double cy = geo.y(f.finding().lat());
            int x = (int) Math.clamp(Math.round(cx - size / 2.0), 0, w - size);
            int y = (int) Math.clamp(Math.round(cy - size / 2.0), 0, h - size);
            tiles.add(new Tile(x, y, size));
        }
        return tiles;
    }

    private static boolean isSea(Tile t, Geo geo, LandMask land) {
        double[][] at = {{t.cx(), t.cy()}, {t.x(), t.y()}, {t.x() + t.size(), t.y()}, {t.x(), t.y() + t.size()},
                {t.x() + t.size(), t.y() + t.size()}};
        int onLand = 0;
        for (double[] p : at) {
            List<Double> ll = geo.lonLat(p[0], p[1]);
            onLand += land.isLand(ll.get(1), ll.get(0)) ? 1 : 0;
        }
        return onLand < 4;
    }

    /** Mostly black: outside the satellite's swath, or no data. */
    private static boolean isEmpty(BufferedImage rgb, Tile t) {
        int black = 0;
        int n = 0;
        for (int y = t.y(); y < t.y() + t.size(); y += 4) {
            for (int x = t.x(); x < t.x() + t.size(); x += 4) {
                black += (rgb.getRGB(x, y) & 0xffffff) == 0 ? 1 : 0;
                n++;
            }
        }
        return black * 2 > n;
    }

    static BufferedImage crop(BufferedImage rgb, Tile t) {
        BufferedImage out = new BufferedImage(t.size(), t.size(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(rgb, 0, 0, t.size(), t.size(), t.x(), t.y(), t.x() + t.size(), t.y() + t.size(), null);
        g.dispose();
        return out;
    }

    static List<String> prompts(String thing) {
        return List.of("a satellite image of " + thing, "an aerial photograph of " + thing, thing + " seen from above");
    }

    /** The ordinary scenes, leaving out any that name the same kind of thing as the description. */
    static List<String> scenesBesides(String text) {
        Set<String> words = words(text);
        Set<String> kinds = KINDS.stream().filter(k -> k.stream().anyMatch(words::contains))
                .flatMap(Set::stream).collect(Collectors.toSet());
        return SCENES.stream().filter(s -> words(s).stream().noneMatch(w -> words.contains(w) || kinds.contains(w))).toList();
    }

    private static Set<String> words(String text) {
        Set<String> common = Set.of("the", "and", "with", "sea", "water", "a", "an", "of", "on", "at", "in", "over", "or");
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z]+"))
                .filter(w -> w.length() > 1 && !common.contains(w)).collect(Collectors.toSet());
    }

    static double[] softmax(float[] tile, float[][] classes) {
        double[] logits = new double[classes.length];
        double max = Double.NEGATIVE_INFINITY;
        for (int c = 0; c < classes.length; c++) {
            logits[c] = LOGIT_SCALE * ClipClient.dot(tile, classes[c]);
            max = Math.max(max, logits[c]);
        }
        double sum = 0;
        for (int c = 0; c < logits.length; c++) {
            logits[c] = Math.exp(logits[c] - max);
            sum += logits[c];
        }
        for (int c = 0; c < logits.length; c++) {
            logits[c] /= sum;
        }
        return logits;
    }

    /** Log of the odds that the tile shows the first class rather than any other; does not saturate like shares. */
    static double logOdds(float[] tile, float[][] classes) {
        double first = LOGIT_SCALE * ClipClient.dot(tile, classes[0]);
        double max = Double.NEGATIVE_INFINITY;
        double[] others = new double[classes.length - 1];
        for (int c = 1; c < classes.length; c++) {
            others[c - 1] = LOGIT_SCALE * ClipClient.dot(tile, classes[c]);
            max = Math.max(max, others[c - 1]);
        }
        double sum = 0;
        for (double o : others) {
            sum += Math.exp(o - max);
        }
        return first - (max + Math.log(sum));
    }

    /** How far each value is above the middle of all of them, in robust standard deviations (median and MAD). */
    static double[] standouts(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double median = sorted[sorted.length / 2];
        double[] dev = Arrays.stream(values).map(v -> Math.abs(v - median)).sorted().toArray();
        double spread = Math.max(1.4826 * dev[dev.length / 2], 1e-6);
        return Arrays.stream(values).map(v -> (v - median) / spread).toArray();
    }

    /** The two ordinary scenes that came closest, with their shares. */
    private static String[] runnersUp(double[] share, List<String> scenes) {
        Integer[] order = new Integer[scenes.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingDouble(i -> -share[i + 1]));
        return Arrays.stream(order).limit(2)
                .map(i -> String.format(Locale.ROOT, "%s (%.0f%%)", scenes.get(i), 100 * share[i + 1])).toArray(String[]::new);
    }

    /** Maps pixels of the picture as read to longitude and latitude, assuming north up. */
    record Geo(double minLon, double minLat, double maxLon, double maxLat, int width, int height) {
        Geo(SatelliteImage image, int width, int height) {
            this(image.getMinLon(), image.getMinLat(), image.getMaxLon(), image.getMaxLat(), width, height);
        }

        List<Double> lonLat(double x, double y) {
            return List.of(round(minLon + x / width * (maxLon - minLon)), round(maxLat - y / height * (maxLat - minLat)));
        }

        double x(double lon) {
            return (lon - minLon) / (maxLon - minLon) * width;
        }

        double y(double lat) {
            return (maxLat - lat) / (maxLat - minLat) * height;
        }

        double metresPerPixel() {
            return (maxLon - minLon) * METRES_PER_DEGREE * Math.cos(Math.toRadians((minLat + maxLat) / 2)) / width;
        }

        private static double round(double v) {
            return Math.round(v * 1e6) / 1e6;
        }
    }
}
