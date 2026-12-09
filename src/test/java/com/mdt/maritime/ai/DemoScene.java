package com.mdt.maritime.ai;

import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.image.GeoTiffFile;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

/**
 * A made-up radar picture of the sea east of Singapore, 3 m per pixel, with objects of known size and place:
 * two life rafts, a container, a capsized boat, a ship, an unidentified patch of debris and an oil slick.
 * The sea has radar speckle, wind streaks and the usual fall-off in brightness across the picture.
 *
 * <p>Run {@link #main} to write it as a GeoTIFF for the demo; the tests check the detector finds every object.
 */
public final class DemoScene {

    public static final int WIDTH = 2400;
    public static final int HEIGHT = 1800;
    public static final double LEFT = 104.000;
    public static final double TOP = 1.300;
    /** 3 m in degrees. */
    public static final double PIXEL = 3 / 111_195.0;

    private static final double SEA = 400;

    /** @param x, y the centre in pixels; length, width in metres; angle in degrees from east, anticlockwise */
    public record Planted(String label, double x, double y, double length, double width, double angle, double brightness) {
    }

    public static final List<Planted> OBJECTS = List.of(
            new Planted("life_raft", 900, 700, 5, 5, 0, 8_000),
            new Planted("life_raft", 1650, 1350, 4, 4, 0, 9_000),
            new Planted("container", 1300, 480, 12.2, 2.44, 10, 6_000),
            new Planted("capsized_boat", 600, 1500, 11, 4.5, 60, 3_500),
            new Planted("vessel", 2000, 420, 85, 15, 115, 14_000),
            new Planted("unknown_object", 450, 300, 30, 24, 30, 2_500));

    /** The slick: centre, size in metres, angle, and how much of the sea's brightness is left inside. */
    public static final Planted SLICK = new Planted("oil_spill", 1150, 1050, 1600, 450, 20, 0.3);

    private DemoScene() {
    }

    public static double lon(double x) {
        return LEFT + (x + 0.5) * PIXEL;
    }

    public static double lat(double y) {
        return TOP - (y + 0.5) * PIXEL;
    }

    public static BufferedImage image(LandMask land) {
        Random random = new Random(42);
        double[] v = new double[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double fallOff = 1.1 - 0.2 * x / WIDTH; // farther from the satellite, darker
                double streaks = 1 + 0.06 * Math.sin((x * 0.8 + y * 0.6) / 40.0) + 0.04 * Math.sin((x * 0.3 - y) / 95.0);
                double base = land.isLand(lat(y), lon(x)) ? 1_100 * (1 + 0.4 * Math.sin(x / 7.0) * Math.cos(y / 9.0)) : SEA;
                // Speckle comes from the many small waves in a pixel; solid objects do not have it.
                v[y * WIDTH + x] = base * fallOff * streaks * slick(x, y) * speckle(random);
            }
        }
        for (Planted p : OBJECTS) {
            paint(v, p);
        }
        BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_USHORT_GRAY);
        WritableRaster raster = img.getRaster();
        int[] levels = new int[v.length];
        for (int i = 0; i < v.length; i++) {
            levels[i] = (int) Math.clamp(Math.round(v[i]), 1, 65_535);
        }
        raster.setSamples(0, 0, WIDTH, HEIGHT, 0, levels);
        return img;
    }

    /** How much of the sea's brightness is left: low inside the slick, with ragged, soft edges. */
    private static double slick(int x, int y) {
        Planted s = SLICK;
        double a = Math.toRadians(s.angle());
        double dx = (x - s.x()) * 3;
        double dy = -(y - s.y()) * 3;
        double along = dx * Math.cos(a) + dy * Math.sin(a);
        double across = -dx * Math.sin(a) + dy * Math.cos(a);
        double theta = Math.atan2(across, along);
        double ragged = 1 + 0.12 * Math.sin(3 * theta + 1) + 0.08 * Math.sin(7 * theta + 2);
        double r = Math.hypot(along / (s.length() / 2), across / (s.width() / 2)) / ragged;
        double inside = Math.clamp((1.08 - r) / 0.16, 0, 1); // a soft edge, tens of metres wide
        return 1 - (1 - s.brightness()) * inside;
    }

    /** Draws a bright rectangle, mixing it with the sea where it only partly covers a pixel. */
    private static void paint(double[] v, Planted p) {
        double a = Math.toRadians(p.angle());
        int reach = (int) Math.ceil(p.length() / 3 / 2) + 2;
        for (int y = (int) p.y() - reach; y <= p.y() + reach; y++) {
            for (int x = (int) p.x() - reach; x <= p.x() + reach; x++) {
                int covered = 0;
                for (int sy = 0; sy < 5; sy++) {
                    for (int sx = 0; sx < 5; sx++) {
                        double dx = (x - p.x() + (sx + 0.5) / 5) * 3;
                        double dy = -(y - p.y() + (sy + 0.5) / 5) * 3;
                        double along = dx * Math.cos(a) + dy * Math.sin(a);
                        double across = -dx * Math.sin(a) + dy * Math.cos(a);
                        if (Math.abs(along) <= p.length() / 2 && Math.abs(across) <= p.width() / 2) {
                            covered++;
                        }
                    }
                }
                double share = covered / 25.0;
                int i = y * WIDTH + x;
                v[i] = (1 - share) * v[i] + share * p.brightness();
            }
        }
    }

    /** Radar speckle averaged over six looks: random, mean 1, about ±40%. */
    private static double speckle(Random random) {
        double sum = 0;
        for (int i = 0; i < 6; i++) {
            sum -= Math.log(1 - random.nextDouble());
        }
        return sum / 6;
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "demo-scene.tif");
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.write(out, GeoTiffFile.create(image(new Coastline()), LEFT, TOP, PIXEL, 0));
        System.out.println("Wrote " + out.toAbsolutePath());
    }
}
