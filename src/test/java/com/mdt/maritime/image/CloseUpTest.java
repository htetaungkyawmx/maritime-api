package com.mdt.maritime.image;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ai.DemoScene;
import com.mdt.maritime.ai.DemoScene.Planted;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CloseUpTest {

    private static final Color MARK = new Color(0xff7a3d);

    @TempDir
    static Path dir;
    static Path scene;
    static SatelliteImage image;

    @BeforeAll
    static void writeDemoScene() throws IOException {
        scene = dir.resolve("scene.tif");
        Files.write(scene, GeoTiffFile.create(DemoScene.image((lat, lon) -> false), DemoScene.LEFT, DemoScene.TOP, DemoScene.PIXEL, 0));
        image = SatelliteImage.builder()
                .minLon(DemoScene.LEFT).maxLon(DemoScene.LEFT + DemoScene.WIDTH * DemoScene.PIXEL)
                .minLat(DemoScene.TOP - DemoScene.HEIGHT * DemoScene.PIXEL).maxLat(DemoScene.TOP)
                .build();
    }

    private static BufferedImage closeUp(Planted p, List<List<Double>> outline, int size) throws IOException {
        byte[] png = CloseUp.png(scene, image, DemoScene.lat(p.y()), DemoScene.lon(p.x()), outline, MARK, size).orElseThrow();
        return ImageIO.read(new ByteArrayInputStream(png));
    }

    private static Planted planted(String label) {
        return DemoScene.OBJECTS.stream().filter(o -> o.label().equals(label)).findFirst().orElseThrow();
    }

    @Test
    void lifeRaftShowsAsABrightSpotInTheMiddle() throws IOException {
        BufferedImage img = closeUp(planted("life_raft"), null, 320);
        assertThat(img.getWidth()).isEqualTo(320);
        assertThat(img.getHeight()).isEqualTo(320);
        double middle = brightest(img, 150, 150, 20);
        double sea = mean(img, 260, 10, 50);
        assertThat(middle).as("raft %.0f, sea %.0f", middle, sea).isGreaterThan(sea + 80);
    }

    @Test
    void cornerMarksUseTheColourAsked() throws IOException {
        BufferedImage img = closeUp(planted("container"), null, 320);
        int marked = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                marked += (img.getRGB(x, y) & 0xffffff) == MARK.getRGB() - 0xff000000 ? 1 : 0;
            }
        }
        assertThat(marked).isGreaterThan(40);
    }

    @Test
    void largeSlickIsShownWhole() throws IOException {
        Planted slick = DemoScene.SLICK;
        double halfX = 800 / 3.0;
        double halfY = 225 / 3.0;
        List<List<Double>> outline = List.of(
                List.of(DemoScene.lon(slick.x() - halfX), DemoScene.lat(slick.y() - halfY)),
                List.of(DemoScene.lon(slick.x() + halfX), DemoScene.lat(slick.y() + halfY)));
        BufferedImage img = closeUp(slick, outline, 320);
        assertThat(img.getWidth()).isEqualTo(320);
        // The slick is darker than the open sea at the edges of the close-up.
        assertThat(mean(img, 150, 150, 20)).isLessThan(mean(img, 280, 10, 30));
    }

    @Test
    void thumbnailsAreSmall() throws IOException {
        assertThat(closeUp(planted("vessel"), null, 64).getWidth()).isEqualTo(64);
    }

    @Test
    void aSpotOffThePictureHasNoCloseUp() {
        assertThat(CloseUp.png(scene, image, 0, 0, null, MARK, 320)).isEmpty();
    }

    @Test
    void aFileThatIsNotAPictureHasNoCloseUp() throws IOException {
        Path junk = Files.writeString(dir.resolve("junk.tif"), "not a picture");
        Optional<byte[]> png = CloseUp.png(junk, image, DemoScene.TOP - 0.001, DemoScene.LEFT + 0.001, null, MARK, 320);
        assertThat(png).isEmpty();
    }

    private static double brightest(BufferedImage img, int x0, int y0, int n) {
        double max = 0;
        for (int y = y0; y < y0 + n; y++) {
            for (int x = x0; x < x0 + n; x++) {
                max = Math.max(max, img.getRGB(x, y) & 0xff);
            }
        }
        return max;
    }

    private static double mean(BufferedImage img, int x0, int y0, int n) {
        double sum = 0;
        for (int y = y0; y < y0 + n; y++) {
            for (int x = x0; x < x0 + n; x++) {
                sum += img.getRGB(x, y) & 0xff;
            }
        }
        return sum / (n * n);
    }
}
