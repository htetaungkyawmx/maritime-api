package com.mdt.maritime.ai;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.image.GeoTiff;
import com.mdt.maritime.image.Preview;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.Sensor;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.web.client.RestClient;

/**
 * Tries the RemoteCLIP search on a GeoTIFF without the server: start ai-service/clip_server.py, then run with
 * {@code <picture.tif> <EO|SAR|THERMAL> "<description>" ["<description>" ...]}.
 */
public final class VisualSearchTry {

    static double metres(AiEngine.Finding a, AiEngine.Finding b) {
        double dy = (a.lat() - b.lat()) * 111_195;
        double dx = (a.lon() - b.lon()) * 111_195 * Math.cos(Math.toRadians(a.lat()));
        return Math.hypot(dx, dy);
    }

    private VisualSearchTry() {
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        BoundingBox box = GeoTiff.locate(file).orElseThrow();
        SatelliteImage image = SatelliteImage.builder().filename(file.getFileName().toString()).sensor(Sensor.valueOf(args[1]))
                .minLon(box.minLon()).minLat(box.minLat()).maxLon(box.maxLon()).maxLat(box.maxLat()).build();
        String url = "http://127.0.0.1:8090";
        ClipClient clip = new ClipClient(RestClient.builder().baseUrl(url).build(), new MaritimeProperties.Clip(true, url));
        String model = clip.model().orElseThrow(() -> new IllegalStateException("Start ai-service/clip_server.py first"));
        BufferedImage rgb = Preview.rgb(file, VisualSearch.MAX_SIDE).orElseThrow();
        Coastline land = new Coastline();
        List<RuleBasedDetector.Found> rules = RuleBasedAiEngine.analyse(file, image, land);
        System.out.printf(Locale.ROOT, "The rules found %d objects%n", rules.size());
        for (String text : Arrays.asList(args).subList(2, args.length)) {
            long t0 = System.nanoTime();
            List<AiEngine.Finding> found = VisualSearch.run(clip, model, rgb, image, land, rules, text, List.of());
            System.out.printf(Locale.ROOT, "%n\"%s\": %d found in %.0f s%n", text, found.size(), (System.nanoTime() - t0) / 1e9);
            for (AiEngine.Finding f : found) {
                double near = rules.stream().mapToDouble(r -> metres(r.finding(), f)).min().orElse(Double.NaN);
                String what = rules.stream().min(java.util.Comparator.comparingDouble(r -> metres(r.finding(), f)))
                        .map(r -> r.finding().label()).orElse("-");
                System.out.printf(Locale.ROOT, "  %.2f  %.5f,%.5f  nearest rule finding %s at %.0f m  %s%n", f.confidence(),
                        f.lat(), f.lon(), what, near, f.explanation().factors().getFirst().value());
            }
        }
    }
}
