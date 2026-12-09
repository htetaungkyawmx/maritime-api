package com.mdt.maritime.ai;

import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.image.GeoTiffFile;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.List;
import java.util.Random;

/**
 * A made-up radar picture of the sea east of Singapore, 3 m per pixel, with objects of known size and place:
 * two life rafts, a container, a capsized boat, three ships, an unidentified patch of debris and an oil slick.
 * Two of the ships broadcast AIS ({@link #AIS}); the small one next to the slick does not.
 * The sea has radar speckle, wind streaks and the usual fall-off in brightness across the picture.
 *
 * <p>Run {@link #main} to write it as a GeoTIFF, with the matching AIS file, for the demo; the tests check the
 * detector finds every object.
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
            new Planted("unknown_object", 450, 300, 30, 24, 30, 2_500),
            new Planted("vessel", 2150, 1250, 140, 22, 20, 15_000),
            new Planted("vessel", 1530, 900, 42, 8, 160, 11_000));

    /** When the demo picture was taken. Upload it with this time, so that the demo AIS file reaches it. */
    public static final Instant CAPTURED = Instant.parse("2026-12-09T02:30:00Z");

    /**
     * A ship broadcasting AIS. Ships report their own GPS position, so for the ships in the picture AIS puts them a
     * little off where the radar shows them.
     *
     * @param x, y the pixel where AIS puts the ship at {@link #CAPTURED}; outside the picture for ships that are
     * @param type the AIS ship type number: 50 pilot, 52 tug, 70 cargo, 80 tanker
     * @param everySeconds how often it reports
     */
    public record AisShip(long mmsi, String name, int type, double x, double y, double sogKn, double cogDeg, int everySeconds) {
    }

    public static final List<AisShip> AIS = List.of(
            new AisShip(563_999_101L, "DEMO HARBOUR STAR", 70, 2030, 400, 10.5, 335, 30), // the ship at 2000, 420
            new AisShip(563_999_102L, "DEMO OCEAN TRADER", 80, 2110, 1300, 12.4, 70, 30), // the tanker at 2150, 1250
            new AisShip(563_999_103L, "DEMO PACIFIC", 70, 350, 1150, 9.0, 250, 180), // says it is here: the picture shows nothing
            new AisShip(563_999_104L, "DEMO PILOT 7", 50, 1200, 2300, 6.0, 300, 60), // south of the picture
            new AisShip(563_999_105L, "DEMO TUG", 52, 2700, -400, 4.0, 200, 60)); // north-east of the picture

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

    /**
     * The AIS ships' reports from half an hour before the picture to half an hour after, as CSV with the column names
     * NOAA MarineCadastre uses. Positions carry a few metres of GPS noise, speed and course a little wobble.
     */
    public static String aisCsv() {
        DateTimeFormatter time = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);
        Random random = new Random(7);
        StringBuilder csv = new StringBuilder("MMSI,BaseDateTime,LAT,LON,SOG,COG,Heading,VesselName,VesselType,TransceiverClass\n");
        for (long s = -1800; s <= 1800; s += 30) {
            for (AisShip ship : AIS) {
                if (Math.floorMod(s, ship.everySeconds()) != 0) {
                    continue;
                }
                double moved = ship.sogKn() * 0.514444 * s;
                double lat = lat(ship.y()) + (moved * Math.cos(Math.toRadians(ship.cogDeg())) + 4 * random.nextGaussian()) / 111_195;
                double lon = lon(ship.x()) + (moved * Math.sin(Math.toRadians(ship.cogDeg())) + 4 * random.nextGaussian())
                        / (111_195 * Math.cos(Math.toRadians(lat)));
                double cog = ship.cogDeg() + random.nextGaussian();
                csv.append(String.format(Locale.ROOT, "%d,%s,%.6f,%.6f,%.1f,%.1f,%.0f,%s,%d,A\n", ship.mmsi(),
                        time.format(CAPTURED.plus(Duration.ofSeconds(s))), lat, lon, ship.sogKn() + 0.15 * random.nextGaussian(),
                        (cog + 360) % 360, (cog + 2 * random.nextGaussian() + 360) % 360, ship.name(), ship.type()));
            }
        }
        return csv.toString();
    }

    /** Writes the picture, and the AIS file next to it as demo-ais.csv. */
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "demo-scene.tif");
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.write(out, GeoTiffFile.create(image(new Coastline()), LEFT, TOP, PIXEL, 0));
        Path ais = out.toAbsolutePath().resolveSibling("demo-ais.csv");
        Files.writeString(ais, aisCsv());
        System.out.println("Wrote " + out.toAbsolutePath() + " and " + ais);
    }
}
