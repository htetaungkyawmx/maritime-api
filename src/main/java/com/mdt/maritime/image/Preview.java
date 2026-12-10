package com.mdt.maritime.image;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import lombok.extern.slf4j.Slf4j;

/** A small PNG of a satellite image, for showing on the map; also the picture as plain RGB for the search. */
@Slf4j
public final class Preview {

    private static final int MAX_SIZE = 2048;

    private Preview() {
    }

    /** Empty when Java cannot decode the picture, for example one with many spectral bands. */
    static Optional<byte[]> png(Path file) {
        return rgb(file, MAX_SIZE).flatMap(img -> {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(img, "png", out);
                return Optional.of(out.toByteArray());
            } catch (IOException e) {
                return Optional.empty();
            }
        });
    }

    /**
     * The picture as 8-bit RGB with the same brightness stretch as the preview, at most {@code maxSize} pixels on
     * its longer side. Empty when Java cannot decode it.
     */
    public static Optional<BufferedImage> rgb(Path file, int maxSize) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int step = Math.max(1, Math.ceilDiv(Math.max(reader.getWidth(0), reader.getHeight(0)), maxSize));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(step, step, 0, 0);
                return Optional.of(toRgb(reader.read(0, param)));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            log.info("No preview for {}: {}", file.getFileName(), e.getMessage());
            return Optional.empty();
        }
    }

    private static BufferedImage toRgb(BufferedImage src) {
        BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        if (src.getColorModel().getComponentSize(0) <= 8) {
            Graphics2D g = rgb.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            return rgb;
        }
        // Scientific data (16-bit, float) would look black: stretch the middle 96% of values to 0..255.
        // Radar backscatter spans a thousandfold range: it is stretched in decibels, as radar pictures are shown.
        Raster raster = src.getRaster();
        int w = src.getWidth();
        int h = src.getHeight();
        int bands = raster.getNumBands() >= 3 ? 3 : 1;
        int[] pixels = new int[w * h];
        for (int band = 0; band < bands; band++) {
            double[] values = raster.getSamples(0, 0, w, h, band, (double[]) null);
            double[] sorted = Arrays.stream(values).filter(v -> Double.isFinite(v) && v != 0).sorted().toArray();
            if (sorted.length == 0) {
                continue;
            }
            boolean radar = bands == 1 && sorted[0] > 0 && sorted[(int) ((sorted.length - 1) * 0.98)] > 10 * sorted[sorted.length / 2];
            if (radar) {
                for (int i = 0; i < values.length; i++) {
                    values[i] = values[i] > 0 ? Math.log10(values[i]) : Double.NaN;
                }
                for (int i = 0; i < sorted.length; i++) {
                    sorted[i] = Math.log10(sorted[i]);
                }
            }
            double low = sorted[(int) (sorted.length * (radar ? 0.01 : 0.02))];
            double high = sorted[(int) ((sorted.length - 1) * (radar ? 0.999 : 0.98))];
            for (int i = 0; i < values.length; i++) {
                double scaled = high > low ? (values[i] - low) / (high - low) * 255 : 0;
                int v = Double.isFinite(scaled) ? (int) Math.clamp(scaled, 0, 255) : 0;
                pixels[i] |= bands == 1 ? v << 16 | v << 8 | v : v << (16 - 8 * band);
            }
        }
        if (bands == 1) { // radar pictures are grey: a grey PNG is a third of the size
            BufferedImage grey = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
            int[] levels = new int[pixels.length];
            for (int i = 0; i < pixels.length; i++) {
                levels[i] = pixels[i] & 0xff;
            }
            grey.getRaster().setSamples(0, 0, w, h, 0, levels);
            return grey;
        }
        rgb.setRGB(0, 0, w, h, pixels, 0, w);
        return rgb;
    }
}
