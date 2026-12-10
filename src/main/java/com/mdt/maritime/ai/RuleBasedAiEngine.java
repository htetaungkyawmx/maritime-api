package com.mdt.maritime.ai;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.ai.RuleBasedDetector.Scene;
import com.mdt.maritime.common.FileStorage;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.image.Preview;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.Sensor;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Finds objects by brightness, size and shape until a trained model is ready. See {@link RuleBasedDetector}. */
@Component
@ConditionalOnProperty(name = "maritime.ai.engine", havingValue = "rules", matchIfMissing = true)
@RequiredArgsConstructor
class RuleBasedAiEngine implements AiEngine {

    /** Larger pictures are read at reduced detail, to keep memory use in bounds. */
    private static final int MAX_SIDE = 3000;
    private static final int MAX_MATCHES = 3;

    /** Words an operator might type, and the labels they mean. */
    private static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("raft", "life_raft"), Map.entry("liferaft", "life_raft"), Map.entry("dinghy", "life_raft"),
            Map.entry("oil", "oil_spill"), Map.entry("slick", "oil_spill"), Map.entry("spill", "oil_spill"),
            Map.entry("container", "container"), Map.entry("box", "container"), Map.entry("cargo", "container"),
            Map.entry("boat", "capsized_boat"), Map.entry("capsized", "capsized_boat"), Map.entry("hull", "capsized_boat"),
            Map.entry("ship", "vessel"), Map.entry("vessel", "vessel"), Map.entry("tanker", "vessel"),
            Map.entry("unknown", "unknown_object"), Map.entry("debris", "unknown_object"), Map.entry("object", "unknown_object"));

    private final FileStorage files;
    private final LandMask land;
    private final ClipClient clip;

    @Override
    public String modelName() {
        return "rules-v1";
    }

    @Override
    public List<Finding> detect(SatelliteImage image) {
        return analyse(image).stream().map(Found::finding).toList();
    }

    @Override
    public List<Finding> search(SatelliteImage image, String text, List<Path> references) {
        // RemoteCLIP learnt from photos: on wide-area radar every square looked "more like a ship than open sea" and
        // ships in a busy strait did not stand out, so radar is searched with the radar detectors below
        Optional<String> model = image.getSensor() == Sensor.SAR ? Optional.empty() : clip.model();
        if (model.isPresent()) {
            BufferedImage rgb = Preview.rgb(files.path(image.getStoredPath()), VisualSearch.MAX_SIDE)
                    .orElseThrow(() -> new IllegalArgumentException("Cannot read this picture format"));
            List<BufferedImage> examples = references.stream()
                    .map(p -> Preview.rgb(p, 1024).orElseThrow(() -> new IllegalArgumentException(
                            "Cannot read the example picture " + p.getFileName())))
                    .toList();
            return VisualSearch.run(clip, model.get(), rgb, image, land, analyse(image), text, examples);
        }
        if (text != null && VisualSearch.thing(text).isPresent()) {
            BufferedImage picture = read(files.path(image.getStoredPath()), MAX_SIDE);
            VisualSearch.requireVisible(text, (image.getMaxLon() - image.getMinLon()) * 111_195
                    * Math.cos(Math.toRadians((image.getMinLat() + image.getMaxLat()) / 2)) / picture.getWidth());
        }
        List<Found> found = analyse(image);
        if (text != null && !text.isBlank()) {
            Set<String> wanted = labelsFor(text);
            found = found.stream().filter(f -> wanted.contains(f.finding().label())).toList();
        }
        Double target = references.isEmpty() ? null : referenceAspect(references);
        if (target == null) {
            return found.stream().map(Found::finding).toList();
        }
        return found.stream()
                .filter(f -> !f.finding().label().equals("oil_spill"))
                .sorted(Comparator.comparingDouble(f -> Math.abs(Math.log(f.aspect() / target))))
                .limit(MAX_MATCHES)
                .map(f -> withReason(f, String.format(Locale.ROOT,
                        "Shape closest to the reference picture%s: length ÷ width %.1f here, %.1f there",
                        references.size() > 1 ? "s" : "", f.aspect(), target)))
                .toList();
    }

    /** The label of the thing a description names: its last word with a meaning, so "a cargo ship" is a vessel. */
    static String labelFor(String text) {
        String label = "unknown_object";
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
            label = WORDS.getOrDefault(w, label);
        }
        return label;
    }

    /** Whether a word names a kind of thing, such as "ship" or "raft". */
    static boolean names(String word) {
        return WORDS.containsKey(word);
    }

    /** The labels a description asks for, e.g. "red life raft" asks for life_raft. */
    static Set<String> labelsFor(String text) {
        return java.util.Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z]+"))
                .map(WORDS::get).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
    }

    private static Finding withReason(Found f, String reason) {
        Finding old = f.finding();
        List<Explanation.Factor> factors = new ArrayList<>(old.explanation().factors());
        factors.addFirst(new Explanation.Factor("match", reason));
        return new Finding(old.label(), old.confidence(), old.lat(), old.lon(),
                new Explanation(old.explanation().summary(), factors), old.outline());
    }

    private List<Found> analyse(SatelliteImage image) {
        return analyse(files.path(image.getStoredPath()), image, land);
    }

    static List<Found> analyse(Path file, SatelliteImage image, LandMask land) {
        BufferedImage picture = read(file, MAX_SIDE);
        Scene scene = new Scene(brightness(picture), picture.getWidth(), picture.getHeight(),
                image.getMinLon(), image.getMinLat(), image.getMaxLon(), image.getMaxLat());
        if (isWideAreaRadar(image, scene)) {
            List<Found> found = new ArrayList<>(SarShipDetector.find(scene, land));
            found.addAll(RuleBasedDetector.slicks(scene, land));
            return found;
        }
        if (scene.metresPerPixel() >= SarShipDetector.MIN_PIXEL_M && image.getSensor() == Sensor.EO) {
            // ships' hulls are often red or green: as bright as the sea on average, but not in their own colour
            return SpotDetector.optical(new Scene(strongestColour(picture), scene.width(), scene.height(),
                    scene.minLon(), scene.minLat(), scene.maxLon(), scene.maxLat()), land);
        }
        if (scene.metresPerPixel() >= SarShipDetector.MIN_PIXEL_M && image.getSensor() == Sensor.THERMAL) {
            return SpotDetector.thermal(scene, land);
        }
        return RuleBasedDetector.find(scene, land);
    }

    /**
     * Radar pictures from satellites such as Sentinel-1, with pixels of several metres: ships are found by
     * comparing each pixel with the sea around it (CFAR). Wide-area optical and thermal pictures use the same idea in
     * {@link SpotDetector}; close-ups use the general rules.
     */
    static boolean isWideAreaRadar(SatelliteImage image, Scene scene) {
        return image.getSensor() == Sensor.SAR && scene.metresPerPixel() >= SarShipDetector.MIN_PIXEL_M;
    }

    /** The main object's length ÷ width, averaged over the reference pictures; null if none shows one clearly. */
    private static Double referenceAspect(List<Path> references) {
        double logSum = 0;
        int n = 0;
        for (Path p : references) {
            BufferedImage img = read(p, 1000);
            Double aspect = RuleBasedDetector.mainObjectAspect(brightness(img), img.getWidth(), img.getHeight());
            if (aspect != null) {
                logSum += Math.log(aspect);
                n++;
            }
        }
        return n == 0 ? null : Math.exp(logSum / n);
    }

    private static BufferedImage read(Path file, int maxSide) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw new IllegalArgumentException("Cannot read this picture format: " + file.getFileName());
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int step = Math.max(1, Math.ceilDiv(Math.max(reader.getWidth(0), reader.getHeight(0)), maxSide));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One value per pixel: the only band, or the strongest of red, green and blue. */
    private static float[] strongestColour(BufferedImage img) {
        Raster r = img.getRaster();
        int bands = Math.min(3, r.getNumBands());
        if (bands < 3) {
            return brightness(img);
        }
        float[] out = new float[img.getWidth() * img.getHeight()];
        for (int b = 0; b < bands; b++) {
            float[] band = r.getSamples(0, 0, img.getWidth(), img.getHeight(), b, (float[]) null);
            for (int i = 0; i < out.length; i++) {
                out[i] = Math.max(out[i], band[i]);
            }
        }
        return out;
    }

    /** One brightness value per pixel: the only band, or the average of red, green and blue. */
    private static float[] brightness(BufferedImage img) {
        Raster r = img.getRaster();
        int w = img.getWidth();
        int h = img.getHeight();
        int bands = Math.min(3, r.getNumBands());
        if (bands == 2) {
            bands = 1; // grey plus transparency
        }
        float[] out = new float[w * h];
        for (int b = 0; b < bands; b++) {
            float[] band = r.getSamples(0, 0, w, h, b, (float[]) null);
            for (int i = 0; i < out.length; i++) {
                out[i] += band[i] / bands;
            }
        }
        return out;
    }
}
