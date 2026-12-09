package com.mdt.maritime.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.ai.RuleBasedDetector.Scene;
import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.common.LandMask;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RuleBasedDetectorTest {

    private static LandMask land;
    private static List<Found> found;

    @BeforeAll
    static void detectInTheDemoScene() throws Exception {
        land = new Coastline();
        BufferedImage img = DemoScene.image(land);
        float[] v = img.getRaster().getSamples(0, 0, img.getWidth(), img.getHeight(), 0, (float[]) null);
        long start = System.nanoTime();
        found = RuleBasedDetector.find(new Scene(v, img.getWidth(), img.getHeight(), DemoScene.LEFT,
                DemoScene.TOP - img.getHeight() * DemoScene.PIXEL, DemoScene.LEFT + img.getWidth() * DemoScene.PIXEL,
                DemoScene.TOP), land);
        System.out.printf("Detected in %d ms:%n", (System.nanoTime() - start) / 1_000_000);
        found.forEach(f -> System.out.printf("  %s %.2f at %.5f, %.5f: %s | %s%n", f.finding().label(),
                f.finding().confidence(), f.finding().lat(), f.finding().lon(), f.finding().explanation().summary(),
                f.finding().explanation().factors().getFirst().value()));
    }

    private static double metres(double lat1, double lon1, double lat2, double lon2) {
        return 111_195 * Math.hypot((lon2 - lon1) * Math.cos(Math.toRadians(lat1)), lat2 - lat1);
    }

    private static float[] speckledSea(int w, int h, long seed) {
        float[] v = new float[w * h];
        Random r = new Random(seed);
        for (int i = 0; i < v.length; i++) {
            double sum = 0;
            for (int look = 0; look < 6; look++) {
                sum -= Math.log(1 - r.nextDouble());
            }
            v[i] = (float) (400 * sum / 6);
        }
        return v;
    }

    @Test
    void theDemoObjectsAreAllAtSea() {
        for (DemoScene.Planted p : DemoScene.OBJECTS) {
            assertThat(land.isLand(DemoScene.lat(p.y()), DemoScene.lon(p.x()))).as(p.label()).isFalse();
        }
    }

    @Test
    void findsEveryObjectWhereItIsAndNamesItRight() {
        List<DemoScene.Planted> all = new ArrayList<>(DemoScene.OBJECTS);
        all.add(DemoScene.SLICK);
        for (DemoScene.Planted p : all) {
            double lat = DemoScene.lat(p.y());
            double lon = DemoScene.lon(p.x());
            assertThat(found).as(p.label() + " at pixel " + p.x() + ", " + p.y())
                    .anySatisfy(f -> {
                        assertThat(f.finding().label()).isEqualTo(p.label());
                        assertThat(metres(lat, lon, f.finding().lat(), f.finding().lon()))
                                .isLessThan(p.label().equals("oil_spill") ? 150 : 15);
                    });
        }
    }

    @Test
    void findsNothingElse() {
        assertThat(found).hasSize(DemoScene.OBJECTS.size() + 1);
    }

    @Test
    void everyFindingExplainsItselfAndHasAnOutline() {
        assertThat(found).allSatisfy(f -> {
            assertThat(f.finding().explanation().summary()).isNotBlank();
            assertThat(f.finding().explanation().factors())
                    .anySatisfy(x -> assertThat(x.value()).contains("not a trained AI model"));
            List<List<Double>> ring = f.finding().outline();
            assertThat(ring).hasSizeGreaterThanOrEqualTo(4);
            assertThat(ring.getFirst()).isEqualTo(ring.getLast());
        });
    }

    @Test
    void lifeRaftsAreConfidentEnoughToRaiseAnAlert() {
        assertThat(found).filteredOn(f -> f.finding().label().equals("life_raft"))
                .hasSize(2)
                .allSatisfy(f -> assertThat(f.finding().confidence()).isGreaterThanOrEqualTo(0.7));
    }

    @Test
    void plainSeaHasNothing() {
        assertThat(RuleBasedDetector.find(new Scene(speckledSea(400, 300, 1), 400, 300, 104.0, 1.25, 104.011, 1.258),
                (lat, lon) -> false)).isEmpty();
    }

    @Test
    void nothingIsLookedForOnLand() {
        float[] v = speckledSea(200, 200, 2);
        v[100 * 200 + 100] = 50_000;
        assertThat(RuleBasedDetector.find(new Scene(v, 200, 200, 104.0, 1.25, 104.005, 1.255), (lat, lon) -> true)).isEmpty();
        assertThat(RuleBasedDetector.find(new Scene(v, 200, 200, 104.0, 1.25, 104.005, 1.255), (lat, lon) -> false)).hasSize(1);
    }

    @Test
    void referenceShapesAreMeasured() {
        float[] bar = new float[60 * 60];
        Arrays.fill(bar, 100);
        for (int y = 27; y < 33; y++) {
            for (int x = 10; x < 50; x++) {
                bar[y * 60 + x] = 900;
            }
        }
        assertThat(RuleBasedDetector.mainObjectAspect(bar, 60, 60)).isBetween(6.0, 7.5);
        float[] flat = new float[60 * 60];
        Arrays.fill(flat, 100);
        assertThat(RuleBasedDetector.mainObjectAspect(flat, 60, 60)).isNull();
    }
}
