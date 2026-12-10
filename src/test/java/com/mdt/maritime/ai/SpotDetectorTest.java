package com.mdt.maritime.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.ai.RuleBasedDetector.Scene;
import com.mdt.maritime.common.LandMask;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Sentinel-2-like and Landsat-like scenes: 10 m and 30 m pixels over the Singapore Strait. */
class SpotDetectorTest {

    private static final double TOP = 1.31;
    private static final double LEFT = 104.0;
    private static final LandMask NO_LAND = (lat, lon) -> false;

    private static Scene scene(float[] v, int w, int h, double pixelM) {
        double d = pixelM / 111_195;
        return new Scene(v, w, h, LEFT, TOP - h * d, LEFT + w * d, TOP);
    }

    private static double lat(int y, double pixelM) {
        return TOP - (y + 0.5) * pixelM / 111_195;
    }

    private static double lon(int x, double pixelM) {
        return LEFT + (x + 0.5) * pixelM / 111_195;
    }

    /** Teal sea at about 70 with sensor noise, as the strongest of red, green and blue. */
    private static float[] sea(int w, int h, long seed) {
        Random r = new Random(seed);
        float[] v = new float[w * h];
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (70 + 3 * r.nextGaussian());
        }
        return v;
    }

    private static void box(float[] v, int w, int x0, int y0, int len, int wid, float value) {
        for (int y = y0; y < y0 + wid; y++) {
            for (int x = x0; x < x0 + len; x++) {
                v[y * w + x] = value;
            }
        }
    }

    @Test
    void findsShipsWithSharpEdgesAndLeavesOutSmallCloudsAndWakes() {
        int w = 600;
        int h = 600;
        float[] v = sea(w, h, 1);
        box(v, w, 100, 100, 18, 4, 210);   // 180 m ship with a red hull
        box(v, w, 400, 150, 9, 2, 240);    // 90 m ship, white
        // a small cloud: bright in the middle, fading out over 8 pixels
        for (int y = 380; y < 420; y++) {
            for (int x = 380; x < 420; x++) {
                double r = Math.hypot(x - 400, y - 400);
                v[y * w + x] = (float) Math.max(v[y * w + x], 70 + 130 * Math.exp(-r * r / 32));
            }
        }
        box(v, w, 100, 500, 80, 2, 170);   // an 800 m bright wake or breaking wave

        List<Found> found = SpotDetector.optical(scene(v, w, h, 10), NO_LAND);

        assertThat(found).hasSize(2).allSatisfy(f -> {
            assertThat(f.finding().label()).isEqualTo("vessel");
            assertThat(f.finding().explanation().factors()).extracting(Explanation.Factor::name).contains("edge", "clouds");
        });
        assertThat(found).anySatisfy(f -> {
            assertThat(f.finding().lat()).isCloseTo(lat(102, 10), org.assertj.core.data.Offset.offset(0.0003));
            assertThat(f.finding().lon()).isCloseTo(lon(109, 10), org.assertj.core.data.Offset.offset(0.0003));
            assertThat(f.finding().explanation().summary()).contains("on dark sea: a ship");
        });
    }

    @Test
    void searchesNoSeaNearLargeClouds() {
        int w = 600;
        int h = 400;
        float[] v = sea(w, h, 2);
        box(v, w, 50, 50, 60, 60, 255);    // a 600 m cloud, 0.36 km²
        box(v, w, 150, 70, 12, 3, 220);    // a ship 400 m from it: hidden in its margin
        box(v, w, 450, 300, 12, 3, 220);   // a ship far from it

        List<Found> found = SpotDetector.optical(scene(v, w, h, 10), NO_LAND);

        assertThat(found).singleElement().satisfies(f -> {
            assertThat(f.finding().lon()).isCloseTo(lon(456, 10), org.assertj.core.data.Offset.offset(0.0003));
            assertThat(f.finding().explanation().factors()).anySatisfy(x ->
                    assertThat(x.value()).contains("under or next to cloud and was not searched"));
        });
    }

    @Test
    void findsOneShipOnceEvenWhenItsHullAndBridgeAreApart() {
        int w = 400;
        int h = 400;
        float[] v = sea(w, h, 3);
        box(v, w, 200, 200, 10, 3, 200);   // hull
        box(v, w, 212, 200, 3, 3, 250);    // bridge, 20 m further on

        assertThat(SpotDetector.optical(scene(v, w, h, 10), NO_LAND)).hasSize(1);
    }

    @Test
    void findsWarmSpotsInLandsatTemperaturesButNeverCallsThemShips() {
        int w = 300;
        int h = 300;
        // Landsat numbers: kelvin = n × 0.00341802 + 149; the sea at 30 °C
        double seaN = (303.15 - 149) / 0.00341802;
        Random r = new Random(4);
        float[] v = new float[w * h];
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (seaN + 0.2 / 0.00341802 * r.nextGaussian());
        }
        box(v, w, 100, 100, 3, 2, (float) ((303.15 + 5 - 149) / 0.00341802));  // 5 K warmer: a ship in the sun
        box(v, w, 200, 200, 2, 2, (float) ((303.15 + 40 - 149) / 0.00341802)); // 40 K warmer: a fire
        box(v, w, 20, 250, 40, 40, 293);                                         // cloud: no temperature

        List<Found> found = SpotDetector.thermal(scene(v, w, h, 30), NO_LAND);

        assertThat(found).hasSize(2).allSatisfy(f -> {
            assertThat(f.finding().label()).isEqualTo("unknown_object");
            assertThat(f.finding().confidence()).isLessThanOrEqualTo(SpotDetector.THERMAL_MAX_CONFIDENCE);
        });
        assertThat(found).anySatisfy(f -> assertThat(f.finding().explanation().summary()).startsWith("Very hot spot at sea"));
        assertThat(found).anySatisfy(f -> assertThat(f.finding().explanation().factors()).anySatisfy(x ->
                assertThat(x.value()).contains("°C here", "30.0 °C in the sea")));
    }
}
