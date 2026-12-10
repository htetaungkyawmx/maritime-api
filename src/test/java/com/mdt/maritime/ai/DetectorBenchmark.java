package com.mdt.maritime.ai;

import com.mdt.maritime.ai.RuleBasedDetector.Found;
import com.mdt.maritime.ai.RuleBasedDetector.Scene;
import com.mdt.maritime.common.LandMask;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.BiFunction;

/**
 * Measures the satellite detectors on made-up pictures where every ship's place and size is known, by picture type
 * and sea condition: how many ships are found by size, false alarms per 100 km², how far off the position is, and
 * time. Run with no arguments; prints a Markdown table. Real pictures are checked separately (see the README).
 */
public final class DetectorBenchmark {

    static final int SIDE = 1500;
    static final int SCENES = 8;
    static final double TOP = 1.31;
    static final double LEFT = 104.0;
    static final LandMask NO_LAND = (lat, lon) -> false;

    private DetectorBenchmark() {
    }

    record Ship(double x, double y, double lengthM) {
    }

    record Picture(float[] v, double pixelM, List<Ship> ships) {
    }

    interface Maker {
        Picture make(Random r);
    }

    record Condition(String type, String name, Maker maker, BiFunction<Scene, LandMask, List<Found>> detector, double matchM) {
    }

    public static void main(String[] args) {
        List<Condition> conditions = List.of(
                new Condition("Radar (Sentinel-1)", "calm sea", r -> radar(r, 0.01, 0), SarShipDetector::find, 100),
                new Condition("Radar (Sentinel-1)", "rough sea, 6 dB brighter", r -> radar(r, 0.04, 0), SarShipDetector::find, 100),
                new Condition("Radar (Sentinel-1)", "sea 6 dB darker across the picture", r -> radar(r, 0.02, 0.6), SarShipDetector::find, 100),
                new Condition("Optical (Sentinel-2)", "clear", r -> optical(r, 70, 3, 0, 0), SpotDetector::optical, 100),
                new Condition("Optical (Sentinel-2)", "haze", r -> optical(r, 100, 3, 0, 0.6), SpotDetector::optical, 100),
                new Condition("Optical (Sentinel-2)", "sun glint", r -> optical(r, 110, 9, 0, 0), SpotDetector::optical, 100),
                new Condition("Optical (Sentinel-2)", "small clouds", r -> optical(r, 70, 3, 40, 0), SpotDetector::optical, 100),
                new Condition("Thermal (Landsat)", "clear", r -> thermal(r, 0.15), SpotDetector::thermal, 150),
                new Condition("Thermal (Landsat)", "noisy", r -> thermal(r, 0.4), SpotDetector::thermal, 150));

        System.out.println("| Picture | Condition | Ships under 50 m | 50 to 150 m | Over 150 m | False alarms per 100 km² | Position error (median) | Time per 100 km² |");
        System.out.println("|---|---|---|---|---|---|---|---|");
        for (Condition c : conditions) {
            Random r = new Random(c.name().hashCode() * 31L + c.type().hashCode());
            int[] planted = new int[3];
            int[] found = new int[3];
            int falseAlarms = 0;
            double km2 = 0;
            long nanos = 0;
            List<Double> errors = new ArrayList<>();
            for (int n = 0; n < SCENES; n++) {
                Picture p = c.maker().make(r);
                double d = p.pixelM() / 111_195;
                int side = (int) Math.round(Math.sqrt(p.v().length));
                Scene s = new Scene(p.v(), side, side, LEFT, TOP - side * d, LEFT + side * d, TOP);
                km2 += Math.pow(side * p.pixelM() / 1000, 2);
                long t0 = System.nanoTime();
                List<Found> got = c.detector().apply(s, NO_LAND);
                nanos += System.nanoTime() - t0;
                boolean[] used = new boolean[got.size()];
                for (Ship ship : p.ships()) {
                    int size = ship.lengthM() < 50 ? 0 : ship.lengthM() <= 150 ? 1 : 2;
                    planted[size]++;
                    double lat = TOP - ship.y() * d;
                    double lon = LEFT + ship.x() * d;
                    int best = -1;
                    double bestM = c.matchM();
                    for (int i = 0; i < got.size(); i++) {
                        double m = Math.hypot((got.get(i).finding().lat() - lat) * 111_195,
                                (got.get(i).finding().lon() - lon) * 111_195);
                        if (!used[i] && m <= bestM) {
                            best = i;
                            bestM = m;
                        }
                    }
                    if (best >= 0) {
                        used[best] = true;
                        found[size]++;
                        errors.add(bestM);
                    }
                }
                for (boolean u : used) {
                    falseAlarms += u ? 0 : 1;
                }
            }
            double[] e = errors.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            System.out.printf(Locale.ROOT, "| %s | %s | %s | %s | %s | %.1f | %s | %.2f s |%n", c.type(), c.name(),
                    share(found[0], planted[0]), share(found[1], planted[1]), share(found[2], planted[2]),
                    100 * falseAlarms / km2, e.length == 0 ? "–" : "%.0f m".formatted(e[e.length / 2]),
                    nanos / 1e9 / km2 * 100);
        }
    }

    private static String share(int found, int planted) {
        return planted == 0 ? "–" : String.format(Locale.ROOT, "%d of %d (%.0f%%)", found, planted, 100.0 * found / planted);
    }

    /** Ships from 15 to 330 m, spread over the picture at least 1.5 km apart. */
    private static List<Ship> ships(Random r, int side, double pixelM, double minM) {
        List<Ship> ships = new ArrayList<>();
        double apart = 1500 / pixelM;
        int margin = (int) (1000 / pixelM);
        while (ships.size() < 30) {
            double x = margin + r.nextDouble() * (side - 2 * margin);
            double y = margin + r.nextDouble() * (side - 2 * margin);
            if (ships.stream().noneMatch(s -> Math.hypot(s.x() - x, s.y() - y) < apart)) {
                ships.add(new Ship(x, y, minM + Math.pow(r.nextDouble(), 1.5) * (330 - minM)));
            }
        }
        return ships;
    }

    /** Paints a ship lying along x or y, length × length/6, centred on its place. */
    private static void paint(float[] v, int side, Ship s, double pixelM, boolean alongX, double value) {
        double len = Math.max(1, s.lengthM() / pixelM);
        double wid = Math.max(1, s.lengthM() / 6 / pixelM);
        double hx = (alongX ? len : wid) / 2;
        double hy = (alongX ? wid : len) / 2;
        for (int y = (int) Math.floor(s.y() - hy); y < Math.ceil(s.y() + hy); y++) {
            for (int x = (int) Math.floor(s.x() - hx); x < Math.ceil(s.x() + hx); x++) {
                double cover = overlap(x, s.x() - hx, s.x() + hx) * overlap(y, s.y() - hy, s.y() + hy);
                // a pixel the ship only partly covers mixes ship and sea
                v[y * side + x] = (float) (v[y * side + x] * (1 - cover) + value * cover);
            }
        }
    }

    private static double overlap(int pixel, double from, double to) {
        return Math.max(0, Math.min(pixel + 1, to) - Math.max(pixel, from));
    }

    /** 4-look speckle; ships 8 to 30 dB above the sea, bigger ones brighter. */
    static Picture radar(Random r, double seaPower, double darkerAcross) {
        int side = SIDE;
        float[] v = new float[side * side];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                double sea = seaPower * Math.pow(10, -darkerAcross * x / side);
                double speckle = 0;
                for (int look = 0; look < 4; look++) {
                    speckle -= Math.log(1 - r.nextDouble());
                }
                v[y * side + x] = (float) (sea * speckle / 4);
            }
        }
        List<Ship> ships = ships(r, side, 10, 15);
        for (Ship s : ships) {
            double sea = seaPower * Math.pow(10, -darkerAcross * s.x() / side);
            double db = 8 + 22 * Math.min(1, s.lengthM() / 250) + 2 * r.nextGaussian();
            double ship = sea * Math.pow(10, db / 10);
            paint(v, side, s, 10, r.nextBoolean(), ship);
        }
        return new Picture(v, 10, ships);
    }

    /**
     * The strongest of red, green and blue: sea at {@code sea} with noise; ships 1.6 to 3.5 times as bright.
     * {@code wisps} small fuzzy clouds; {@code haze} lifts everything and takes part of the ships' contrast away.
     */
    static Picture optical(Random r, double sea, double noise, int wisps, double haze) {
        int side = SIDE;
        float[] v = new float[side * side];
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (sea + noise * r.nextGaussian());
        }
        List<Ship> ships = ships(r, side, 10, 15);
        for (Ship s : ships) {
            double ratio = 1.6 + r.nextDouble() * 1.9;
            double ship = Math.min(255, 70 * ratio * (1 - haze) + sea * haze + (sea - 70));
            paint(v, side, s, 10, r.nextBoolean(), ship);
        }
        for (int k = 0; k < wisps; k++) {
            double cx = r.nextDouble() * side;
            double cy = r.nextDouble() * side;
            double sigma = 2 + r.nextDouble() * 4;
            double amp = 50 + r.nextDouble() * 90;
            for (int y = (int) Math.max(0, cy - 4 * sigma); y < Math.min(side, cy + 4 * sigma); y++) {
                for (int x = (int) Math.max(0, cx - 4 * sigma); x < Math.min(side, cx + 4 * sigma); x++) {
                    double rr = (x - cx) * (x - cx) + (y - cy) * (y - cy);
                    v[y * side + x] = (float) Math.min(255, v[y * side + x] + amp * Math.exp(-rr / (2 * sigma * sigma)));
                }
            }
        }
        for (int i = 0; i < v.length; i++) {
            v[i] = Math.clamp(v[i], 1, 255);
        }
        return new Picture(v, 10, ships);
    }

    /** Landsat numbers at 30 m: sea at 30 °C; ships 1 to 6 K warmer, blurred by the sensor's 100 m footprint. */
    static Picture thermal(Random r, double noiseK) {
        int side = SIDE / 3;
        double scale = SpotDetector.KELVIN_SCALE;
        double[] excess = new double[side * side];
        List<Ship> ships = ships(r, side, 30, 60);
        for (Ship s : ships) {
            double warmer = 1 + 5 * r.nextDouble();
            float[] tmp = new float[side * side];
            paint(tmp, side, s, 30, r.nextBoolean(), warmer);
            for (int i = 0; i < tmp.length; i++) {
                excess[i] += tmp[i];
            }
        }
        double[] blurred = blur(excess, side, 100 / 30.0 / 2.355);
        float[] v = new float[side * side];
        for (int i = 0; i < v.length; i++) {
            double k = 303.15 + blurred[i] + noiseK * r.nextGaussian();
            v[i] = (float) ((k - SpotDetector.KELVIN_OFFSET) / scale);
        }
        return new Picture(v, 30, ships);
    }

    private static double[] blur(double[] v, int side, double sigma) {
        int reach = (int) Math.ceil(3 * sigma);
        double[] k = new double[2 * reach + 1];
        double sum = 0;
        for (int i = -reach; i <= reach; i++) {
            k[i + reach] = Math.exp(-i * i / (2 * sigma * sigma));
            sum += k[i + reach];
        }
        for (int i = 0; i < k.length; i++) {
            k[i] /= sum;
        }
        double[] a = new double[v.length];
        double[] b = new double[v.length];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                double s = 0;
                for (int i = -reach; i <= reach; i++) {
                    s += k[i + reach] * v[y * side + Math.clamp(x + i, 0, side - 1)];
                }
                a[y * side + x] = s;
            }
        }
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                double s = 0;
                for (int i = -reach; i <= reach; i++) {
                    s += k[i + reach] * a[Math.clamp(y + i, 0, side - 1) * side + x];
                }
                b[y * side + x] = s;
            }
        }
        return Arrays.copyOf(b, b.length);
    }
}
