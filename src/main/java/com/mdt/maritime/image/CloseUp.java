package com.mdt.maritime.image;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import lombok.extern.slf4j.Slf4j;

/**
 * A close-up of one spot of a satellite picture, so an operator can look at a detection before confirming it.
 * Only the part around the object is read; its contrast is stretched, it is enlarged with every pixel kept sharp,
 * corner marks frame the object and a bar shows the scale.
 */
@Slf4j
final class CloseUp {

    static final int MIN_SIZE = 64;
    static final int MAX_SIZE = 640;
    /** At least this many picture pixels across, so the sea around a small object shows. */
    private static final int MIN_WINDOW = 40;
    private static final int MAX_WINDOW = 2000;
    /** How many times wider than the object the close-up is. */
    private static final double CONTEXT = 3;
    /** Below this size a close-up is a thumbnail: it shows less sea, so a small object is still visible. */
    private static final int THUMBNAIL = 160;
    private static final int MIN_THUMBNAIL_WINDOW = 16;
    private static final double THUMBNAIL_CONTEXT = 2;
    /**
     * The typical value is drawn at this share of white, so white starts at four times the typical sea: the
     * brightness the detector itself asks of an object. Sea speckle stays grey and objects stand out.
     */
    private static final double SEA_SHARE_OF_WHITE = 0.25;
    private static final double METRES_PER_DEGREE = 111_195;
    private static final Color OUTSIDE = new Color(0x0c1219);

    private CloseUp() {
    }

    /**
     * @param outline the object's outline as [lon, lat] points, or null to frame just the spot
     * @param size    width and height of the PNG, in pixels
     * @return empty when Java cannot decode the picture or the spot is not on it
     */
    static Optional<byte[]> png(Path file, SatelliteImage image, double lat, double lon, List<List<Double>> outline,
                                Color mark, int size) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                return draw(reader, image, lat, lon, outline, mark, size);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            log.info("No close-up from {}: {}", file.getFileName(), e.getMessage());
            return Optional.empty();
        }
    }

    private static Optional<byte[]> draw(ImageReader reader, SatelliteImage image, double lat, double lon,
                                         List<List<Double>> outline, Color mark, int size) throws IOException {
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        double pxPerLon = width / (image.getMaxLon() - image.getMinLon());
        double pxPerLat = height / (image.getMaxLat() - image.getMinLat());
        double cx = (lon - image.getMinLon()) * pxPerLon;
        double cy = (image.getMaxLat() - lat) * pxPerLat;
        if (cx < 0 || cy < 0 || cx > width || cy > height) {
            return Optional.empty();
        }

        // The object's box, in picture pixels.
        double minX = cx;
        double maxX = cx;
        double minY = cy;
        double maxY = cy;
        for (List<Double> p : outline == null ? List.<List<Double>>of() : outline) {
            double x = (p.get(0) - image.getMinLon()) * pxPerLon;
            double y = (image.getMaxLat() - p.get(1)) * pxPerLat;
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
        }
        boolean thumbnail = size < THUMBNAIL;
        int side = (int) Math.clamp(Math.ceil((thumbnail ? THUMBNAIL_CONTEXT : CONTEXT) * Math.max(maxX - minX, maxY - minY)),
                thumbnail ? MIN_THUMBNAIL_WINDOW : MIN_WINDOW, MAX_WINDOW);
        int x0 = (int) Math.round((minX + maxX - side) / 2);
        int y0 = (int) Math.round((minY + maxY - side) / 2);
        Rectangle inside = new Rectangle(x0, y0, side, side).intersection(new Rectangle(0, 0, width, height));

        ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceRegion(inside);
        int step = Math.max(1, side / size); // a large slick is read at reduced detail
        param.setSourceSubsampling(step, step, 0, 0);
        BufferedImage part = stretch(reader.read(0, param));

        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        double scale = (double) size / side; // close-up pixels per picture pixel
        g.setColor(OUTSIDE); // beyond the edge of the picture
        g.fillRect(0, 0, size, size);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(part, (int) Math.round((inside.x - x0) * scale), (int) Math.round((inside.y - y0) * scale),
                (int) Math.round(inside.width * scale), (int) Math.round(inside.height * scale), null);

        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        brackets(g, (minX - x0) * scale, (minY - y0) * scale, (maxX - x0) * scale, (maxY - y0) * scale, mark, size);
        if (!thumbnail) {
            double metresPerPixel = METRES_PER_DEGREE * Math.cos(Math.toRadians(lat)) / pxPerLon / scale;
            scaleBar(g, metresPerPixel, size);
        }
        g.dispose();

        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(out, "png", png);
        return Optional.of(png.toByteArray());
    }

    /**
     * Spreads the values over black to white, the same for every band so colours keep their hue. White is at least
     * a few times the typical value, so sea speckle stays grey and only bright objects reach white.
     */
    static BufferedImage stretch(BufferedImage src) {
        if (src.getColorModel() instanceof IndexColorModel) { // the samples are palette numbers, not brightness
            BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            src = rgb;
        }
        Raster raster = src.getRaster();
        int w = src.getWidth();
        int h = src.getHeight();
        int bands = raster.getNumBands() >= 3 ? 3 : 1; // grey, grey and transparency, or colour
        double[][] values = new double[bands][];
        for (int b = 0; b < bands; b++) {
            values[b] = raster.getSamples(0, 0, w, h, b, (double[]) null);
        }
        double[] sorted = Arrays.stream(values).flatMapToDouble(Arrays::stream).filter(Double::isFinite).sorted().toArray();
        double low = sorted.length == 0 ? 0 : sorted[(int) (sorted.length * 0.02)];
        double high = sorted.length == 0 ? 1 : Math.max(sorted[(int) ((sorted.length - 1) * 0.995)],
                low + (sorted[sorted.length / 2] - low) / SEA_SHARE_OF_WHITE);
        double range = high > low ? high - low : 1;

        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] pixels = new int[w * h];
        for (int i = 0; i < pixels.length; i++) {
            int rgb = 0;
            for (int b = 0; b < 3; b++) {
                double v = values[Math.min(b, bands - 1)][i];
                int level = Double.isFinite(v) ? (int) Math.clamp((v - low) / range * 255, 0, 255) : 0;
                rgb |= level << (16 - 8 * b);
            }
            pixels[i] = rgb;
        }
        out.setRGB(0, 0, w, h, pixels, 0, w);
        return out;
    }

    /** Four corner marks around the object, with a dark edge so they show on bright and dark sea alike. */
    private static void brackets(Graphics2D g, double x1, double y1, double x2, double y2, Color mark, int size) {
        double pad = Math.max(4, 0.15 * Math.max(x2 - x1, y2 - y1));
        double minHalf = size / 16.0; // a one-pixel spot still gets a frame you can see
        double cx = (x1 + x2) / 2;
        double cy = (y1 + y2) / 2;
        double halfW = Math.max(minHalf, (x2 - x1) / 2 + pad);
        double halfH = Math.max(minHalf, (y2 - y1) / 2 + pad);
        double left = cx - halfW;
        double right = cx + halfW;
        double top = cy - halfH;
        double bottom = cy + halfH;
        double arm = Math.max(5, 0.3 * Math.min(right - left, bottom - top));

        Path2D corners = new Path2D.Double();
        for (double[] c : new double[][] {{left, top, 1, 1}, {right, top, -1, 1}, {left, bottom, 1, -1}, {right, bottom, -1, -1}}) {
            corners.moveTo(c[0] + c[2] * arm, c[1]);
            corners.lineTo(c[0], c[1]);
            corners.lineTo(c[0], c[1] + c[3] * arm);
        }
        float width = size >= THUMBNAIL ? 2.5f : 2f;
        g.setStroke(new BasicStroke(width + 2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(0, 0, 0, 150));
        g.draw(corners);
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(mark);
        g.draw(corners);
    }

    /** A bar of a round length (1, 2 or 5 times a power of ten) about a quarter of the width, bottom left. */
    private static void scaleBar(Graphics2D g, double metresPerPixel, int size) {
        double target = 0.25 * size * metresPerPixel;
        double power = Math.pow(10, Math.floor(Math.log10(target)));
        double metres = power;
        for (double f : new double[] {5, 2}) {
            if (f * power <= target) {
                metres = f * power;
                break;
            }
        }
        int length = (int) Math.round(metres / metresPerPixel);
        int margin = 12;
        int y = size - margin;
        String text = metres >= 1000 ? Math.round(metres / 1000) + " km" : Math.round(metres) + " m";
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(11, size / 26)));

        g.setStroke(new BasicStroke(6, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        g.setColor(new Color(0, 0, 0, 160));
        g.drawLine(margin - 1, y, margin + length + 1, y);
        g.setStroke(new BasicStroke(3, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        g.setColor(Color.WHITE);
        g.drawLine(margin, y, margin + length, y);

        int textY = y - 7;
        g.setColor(new Color(0, 0, 0, 180));
        g.drawString(text, margin + 1, textY + 1);
        g.setColor(Color.WHITE);
        g.drawString(text, margin, textY);
    }
}
