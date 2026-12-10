package com.mdt.maritime.ai;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.image.GeoTiff;
import com.mdt.maritime.image.Preview;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.Sensor;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;

/**
 * Runs the detectors on a GeoTIFF without the server and draws what they found:
 * {@code <picture.tif> <EO|SAR|THERMAL> <out.png> [found.csv]}. Yellow: vessels; cyan: other objects; magenta: slicks.
 */
public final class DetectorTry {

    private DetectorTry() {
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        BoundingBox box = GeoTiff.locate(file).orElseThrow();
        SatelliteImage image = SatelliteImage.builder().filename(file.getFileName().toString()).sensor(Sensor.valueOf(args[1]))
                .minLon(box.minLon()).minLat(box.minLat()).maxLon(box.maxLon()).maxLat(box.maxLat()).build();
        long t0 = System.nanoTime();
        List<RuleBasedDetector.Found> found = RuleBasedAiEngine.analyse(file, image, new Coastline());
        double seconds = (System.nanoTime() - t0) / 1e9;
        Map<String, Integer> byLabel = new TreeMap<>();
        found.forEach(f -> byLabel.merge(f.finding().label(), 1, Integer::sum));
        System.out.printf(Locale.ROOT, "%d found in %.1f s: %s%n", found.size(), seconds, byLabel);
        found.stream().limit(8).forEach(f -> System.out.printf(Locale.ROOT, "  %.2f %-15s %.5f,%.5f  %s | %s%n",
                f.finding().confidence(), f.finding().label(), f.finding().lat(), f.finding().lon(),
                f.finding().explanation().summary(), f.finding().explanation().factors().get(1).value()));
        if (args.length > 3) {
            try (java.io.PrintWriter csv = new java.io.PrintWriter(args[3])) {
                csv.println("lat,lon,label,confidence");
                found.forEach(f -> csv.printf(Locale.ROOT, "%.6f,%.6f,%s,%.2f%n", f.finding().lat(), f.finding().lon(),
                        f.finding().label(), f.finding().confidence()));
            }
        }
        BufferedImage rgb = Preview.rgb(file, 2048).orElseThrow();
        BufferedImage out = new BufferedImage(rgb.getWidth(), rgb.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(rgb, 0, 0, null);
        g.setStroke(new BasicStroke(2));
        for (RuleBasedDetector.Found f : found) {
            double x = (f.finding().lon() - box.minLon()) / (box.maxLon() - box.minLon()) * out.getWidth();
            double y = (box.maxLat() - f.finding().lat()) / (box.maxLat() - box.minLat()) * out.getHeight();
            g.setColor(switch (f.finding().label()) {
                case "vessel" -> Color.YELLOW;
                case "oil_spill" -> Color.MAGENTA;
                default -> Color.CYAN;
            });
            g.drawOval((int) x - 9, (int) y - 9, 18, 18);
        }
        g.dispose();
        ImageIO.write(out, "png", Path.of(args[2]).toFile());
    }
}
