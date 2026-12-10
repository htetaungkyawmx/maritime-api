package com.mdt.maritime.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.Sensor;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The search with a stand-in for RemoteCLIP: a square looks more like the description the brighter its brightest
 * pixel, and plain sea varies a little from square to square.
 */
class VisualSearchTest {

    private static final int SIDE = 960;
    private static final double D = 10.0 / 111_195;
    private static final LandMask NO_LAND = (lat, lon) -> false;
    private static final SatelliteImage IMAGE = SatelliteImage.builder().sensor(Sensor.EO)
            .minLon(104.0).minLat(1.2).maxLon(104.0 + SIDE * D).maxLat(1.2 + SIDE * D).build();

    private ClipClient clip;
    private BufferedImage rgb;

    @BeforeEach
    void setUp() {
        clip = mock(ClipClient.class);
        // the description points one way, every ordinary scene another
        when(clip.text(anyList())).thenAnswer(i -> {
            List<String> prompts = i.getArgument(0);
            return prompts.stream().map(p -> p.contains("a ship") ? new float[] {1, 0} : new float[] {0, 1}).toArray(float[][]::new);
        });
        when(clip.images(anyList())).thenAnswer(i -> {
            List<BufferedImage> crops = i.getArgument(0);
            return crops.stream().map(VisualSearchTest::seen).toArray(float[][]::new);
        });
        rgb = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(5);
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                int g = 55 + r.nextInt(10);
                rgb.setRGB(x, y, g << 16 | g << 8 | g);
            }
        }
    }

    /** Plain sea leans to "ordinary scene"; a faint object just tips the balance; a clear one stands far out. */
    private static float[] seen(BufferedImage crop) {
        int brightest = 0;
        int[] pixels = crop.getRGB(0, 0, crop.getWidth(), crop.getHeight(), null, 0, crop.getWidth());
        for (int p : pixels) {
            brightest = Math.max(brightest, p & 0xff);
        }
        // against the 7 or so ordinary scenes: about 2 standard deviations below even odds for plain sea, a faint
        // object just above even odds (3 standard deviations out), a clear one 8 out
        double toward = brightest >= 240 ? 1.08 : brightest >= 200 ? 1.0325
                : 1.0 + 0.01 * new Random(Arrays.hashCode(pixels)).nextGaussian();
        double norm = Math.hypot(toward, 1);
        return new float[] {(float) (toward / norm), (float) (1 / norm)};
    }

    private void paint(int x0, int y0, int value) {
        for (int y = y0; y < y0 + 3; y++) {
            for (int x = x0; x < x0 + 10; x++) {
                rgb.setRGB(x, y, value << 16 | value << 8 | value);
            }
        }
    }

    private static Found detected(int x, int y) {
        double lat = 1.2 + (SIDE - y) * D;
        double lon = 104.0 + x * D;
        return new Found(new AiEngine.Finding("vessel", 0.7, lat, lon,
                new Explanation("Bright object about 100 m long on dark sea: a ship", List.of(
                        new Explanation.Factor("size", "About 100 m × 30 m"),
                        new Explanation.Factor("method", "Local contrast test"))),
                List.of()), 3);
    }

    @Test
    void acceptsAWeakMatchOnlyWhereTheDetectorsAlsoFoundSomething() {
        paint(200, 200, 210);  // faint, found by the detectors
        paint(700, 700, 210);  // just as faint, not found by them
        paint(700, 200, 250);  // clear, not found by them

        List<AiEngine.Finding> found = VisualSearch.run(clip, "RemoteCLIP ViT-B-32", rgb, IMAGE, NO_LAND,
                List.of(detected(205, 201)), "a ship", List.of());

        assertThat(found).hasSize(2);
        assertThat(found).anySatisfy(f -> {
            assertThat(f.lat()).isEqualTo(1.2 + (SIDE - 201) * D);
            assertThat(f.lon()).isEqualTo(104.0 + 205 * D);
            assertThat(f.confidence()).isGreaterThanOrEqualTo(0.5);
            assertThat(f.model()).isEqualTo("RemoteCLIP ViT-B-32");
            assertThat(f.explanation().factors().getFirst().value()).startsWith("The detectors found an object here (vessel, 70%)");
            assertThat(f.explanation().factors()).extracting(Explanation.Factor::name).contains("size").doesNotContain("method");
        });
        assertThat(found).anySatisfy(f -> {
            assertThat(f.lon()).isBetween(104.0 + 600 * D, 104.0 + 800 * D);
            assertThat(f.lat()).isBetween(1.2 + (SIDE - 300) * D, 1.2 + (SIDE - 100) * D);
            assertThat(f.explanation().factors().getFirst().value()).startsWith("Stands out");
        });
    }

    /** An object the detectors measured, with a 2 m wide outline of the given length. */
    private static Found measured(int x, int y, double degreesPerPixel, double lengthM) {
        double lat = 1.2 + (SIDE - y) * degreesPerPixel;
        double lon = 104.0 + x * degreesPerPixel;
        double dx = lengthM / 2 / (111_195 * Math.cos(Math.toRadians(lat)));
        double dy = 1.0 / 111_195;
        List<List<Double>> outline = List.of(List.of(lon - dx, lat - dy), List.of(lon + dx, lat - dy),
                List.of(lon + dx, lat + dy), List.of(lon - dx, lat + dy), List.of(lon - dx, lat - dy));
        return new Found(new AiEngine.Finding("vessel", 0.7, lat, lon,
                new Explanation("Bright object", List.of(new Explanation.Factor("size", "About %.0f m".formatted(lengthM)))),
                outline), 3);
    }

    @Test
    void refusesThingsSmallerThanTwoPixelsWithoutAskingTheModel() {
        assertThatThrownBy(() -> VisualSearch.run(clip, "m", rgb, IMAGE, NO_LAND, List.of(), "an orange life raft", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be seen")
                .hasMessageContaining("its 10 m pixels")
                .hasMessageContaining("pixels of 3 m or finer");
        verify(clip, never()).images(anyList());
        assertThat(VisualSearch.run(clip, "m", rgb, IMAGE, NO_LAND, List.of(), "a ship", List.of())).isEmpty();
    }

    @Test
    void theLastNamedThingDecidesItsSizeAndLabel() {
        assertThat(VisualSearch.thing("a ship's life raft")).hasValue(new VisualSearch.Thing("raft", 6.0));
        assertThat(VisualSearch.thing("a life raft near a ship")).isEmpty();
        assertThat(VisualSearch.thing("a person in the water")).hasValue(new VisualSearch.Thing("person", 2.0));
        assertThat(VisualSearch.thing("an oil spill")).isEmpty();
        assertThat(RuleBasedAiEngine.labelFor("a cargo ship")).isEqualTo("vessel");
        assertThat(RuleBasedAiEngine.labelFor("an orange life raft")).isEqualTo("life_raft");
        assertThat(RuleBasedAiEngine.labelFor("a person in the water")).isEqualTo("unknown_object");
    }

    @Test
    void doesNotTakeAShipTheDetectorsMeasuredForALifeRaft() {
        double d1 = 1.0 / 111_195;
        SatelliteImage fine = SatelliteImage.builder().sensor(Sensor.EO)
                .minLon(104.0).minLat(1.2).maxLon(104.0 + SIDE * d1).maxLat(1.2 + SIDE * d1).build();
        when(clip.text(anyList())).thenAnswer(i -> {
            List<String> prompts = i.getArgument(0);
            return prompts.stream().map(p -> p.contains("life raft") ? new float[] {1, 0} : new float[] {0, 1}).toArray(float[][]::new);
        });
        paint(200, 200, 250);  // a 40 m ship: looks just as much like a raft to the model
        paint(700, 700, 250);  // a 4 m raft

        List<AiEngine.Finding> found = VisualSearch.run(clip, "m", rgb, fine, NO_LAND,
                List.of(measured(205, 201, d1, 40), measured(705, 701, d1, 4)), "an orange life raft", List.of());

        assertThat(found).singleElement().satisfies(f -> {
            assertThat(f.label()).isEqualTo("life_raft");
            assertThat(f.lon()).isBetween(104.0 + 650 * d1, 104.0 + 760 * d1);
            assertThat(f.lat()).isBetween(1.2 + (SIDE - 760) * d1, 1.2 + (SIDE - 650) * d1);
        });
    }

    @Test
    void findsNothingInPlainSea() {
        assertThat(VisualSearch.run(clip, "m", rgb, IMAGE, NO_LAND, List.of(), "a ship", List.of())).isEmpty();
    }
}
