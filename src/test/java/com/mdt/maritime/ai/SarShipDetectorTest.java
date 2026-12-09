package com.mdt.maritime.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.ai.RuleBasedDetector.Scene;
import com.mdt.maritime.common.LandMask;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A Sentinel-1-like scene: 10 m pixels, 4-look speckle, sea darker towards one side, ships with sidelobe crosses. */
class SarShipDetectorTest {

    private static final int W = 800;
    private static final int H = 800;
    private static final double PIXEL_M = 10;
    private static final double TOP = 57.80;
    private static final double LEFT = 10.40;
    private static final double D_LAT = PIXEL_M / 111_195;
    private static final double D_LON = PIXEL_M / (111_195 * Math.cos(Math.toRadians(TOP - H * D_LAT / 2)));
    /** Columns from here to the right are land. */
    private static final int COAST_X = 700;

    private record Target(String label, int x, int y, int lengthPx, int widthPx, double db) {
    }

    private static final List<Target> TARGETS = List.of(
            new Target("vessel", 200, 200, 25, 4, 30),  // 250 m tanker, very bright, sidelobes
            new Target("vessel", 450, 500, 12, 2, 20),  // 120 m cargo ship
            new Target("unknown_object", 300, 650, 1, 1, 18)); // small boat or buoy

    private static final LandMask LAND = (lat, lon) -> lon >= LEFT + COAST_X * D_LON;
    private static List<Found> found;
    private static long ms;

    @BeforeAll
    static void detect() {
        float[] v = new float[W * H];
        Random r = new Random(7);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                // the sea gets 6 dB darker across the picture, as it does with the radar's viewing angle
                double sea = 0.02 * Math.pow(10, -0.6 * x / W);
                double speckle = 0;
                for (int look = 0; look < 4; look++) {
                    speckle -= Math.log(1 - r.nextDouble());
                }
                v[y * W + x] = (float) (x >= COAST_X ? 0.3 * speckle / 4 : sea * speckle / 4);
            }
        }
        for (Target t : TARGETS) {
            double sea = 0.02 * Math.pow(10, -0.6 * t.x() / W);
            double peak = sea * Math.pow(10, t.db() / 10);
            for (int dy = 0; dy < t.widthPx(); dy++) {
                for (int dx = 0; dx < t.lengthPx(); dx++) {
                    v[(t.y() + dy) * W + t.x() + dx] = (float) peak;
                }
            }
            if (t.db() >= 30) { // a broken cross of sidelobes 20 dB below the peak, out to 600 m
                for (int d = 8; d < 60; d++) {
                    if (d / 6 % 2 == 0) {
                        v[t.y() * W + t.x() + t.lengthPx() / 2 + d] = (float) (peak / 100);
                        v[(t.y() + d) * W + t.x() + t.lengthPx() / 2] = (float) (peak / 100);
                        v[(t.y() - d) * W + t.x() + t.lengthPx() / 2] = (float) (peak / 100);
                    }
                }
            }
        }
        v[100 * W + 600] = (float) (0.02 * Math.pow(10, -0.6 * 600 / W) * Math.pow(10, 1.2)); // one 12 dB speckle spike
        long start = System.nanoTime();
        found = SarShipDetector.find(new Scene(v, W, H, LEFT, TOP - H * D_LAT, LEFT + W * D_LON, TOP), LAND);
        ms = (System.nanoTime() - start) / 1_000_000;
        found.forEach(f -> System.out.printf("  %s %.2f %s%n", f.finding().label(), f.finding().confidence(),
                f.finding().explanation().factors().getFirst().value()));
    }

    private static double metresTo(Found f, Target t) {
        double lat = TOP - (t.y() + t.widthPx() / 2.0) * D_LAT;
        double lon = LEFT + (t.x() + t.lengthPx() / 2.0) * D_LON;
        return 111_195 * Math.hypot((f.finding().lon() - lon) * Math.cos(Math.toRadians(lat)), f.finding().lat() - lat);
    }

    @Test
    void findsEachTargetOnceWithTheRightLabel() {
        assertThat(found).hasSize(TARGETS.size());
        for (Target t : TARGETS) {
            assertThat(found).as(t.toString())
                    .filteredOn(f -> metresTo(f, t) < 30)
                    .singleElement()
                    .satisfies(f -> assertThat(f.finding().label()).isEqualTo(t.label()));
        }
    }

    @Test
    void measuresShipsAfterTakingOffTheBlur() {
        Found tanker = found.stream().filter(f -> metresTo(f, TARGETS.get(0)) < 30).findFirst().orElseThrow();
        String size = tanker.finding().explanation().factors().getFirst().value();
        int length = Integer.parseInt(size.replaceAll("^About (\\d+) m.*", "$1"));
        assertThat(length).isBetween(200, 280);
    }

    @Test
    void ignoresSidelobesSpeckleAndLand() {
        // the broken sidelobe arms, the 12 dB spike and the bright land would each be a finding otherwise
        assertThat(found).allSatisfy(f -> assertThat(TARGETS).anyMatch(t -> metresTo(f, t) < 30));
    }

    @Test
    void keepsSmallReturnsBelowTheAlertLevel() {
        assertThat(found).filteredOn(f -> f.finding().label().equals("unknown_object"))
                .allSatisfy(f -> assertThat(f.finding().confidence()).isLessThanOrEqualTo(SarShipDetector.SMALL_MAX_CONFIDENCE));
        assertThat(found).filteredOn(f -> f.finding().label().equals("vessel"))
                .allSatisfy(f -> assertThat(f.finding().confidence()).isGreaterThanOrEqualTo(0.7));
    }

    @Test
    void isQuick() {
        assertThat(ms).isLessThan(3000);
    }
}
