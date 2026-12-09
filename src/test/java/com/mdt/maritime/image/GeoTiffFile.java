package com.mdt.maritime.image;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.plugins.tiff.GeoTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.plugins.tiff.TIFFTag;
import javax.imageio.stream.ImageOutputStream;

/** Makes small 16-bit GeoTIFFs for the tests. */
public final class GeoTiffFile {

    private GeoTiffFile() {
    }

    /** @param epsg 0 for plain lon/lat, otherwise a projected coordinate system */
    public static byte[] create(int width, int height, double left, double top, double pixel, int epsg) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_USHORT_GRAY);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                img.getRaster().setSample(x, y, 0, 1000 + 10 * x);
            }
        }
        return create(img, left, top, pixel, epsg);
    }

    /** Writes a picture as a compressed GeoTIFF whose top-left corner is at (left, top). */
    public static byte[] create(BufferedImage img, double left, double top, double pixel, int epsg) {
        char[] keys = epsg == 0
                ? new char[] {1, 1, 0, 3, 1024, 0, 1, 2, 1025, 0, 1, 1, 2048, 0, 1, 4326}
                : new char[] {1, 1, 0, 3, 1024, 0, 1, 1, 1025, 0, 1, 1, 3072, 0, 1, (char) epsg};
        ImageWriter writer = ImageIO.getImageWritersByFormatName("tiff").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            TIFFDirectory dir = TIFFDirectory.createFromMetadata(
                    writer.getDefaultImageMetadata(new ImageTypeSpecifier(img), writer.getDefaultWriteParam()));
            GeoTIFFTagSet tags = GeoTIFFTagSet.getInstance();
            dir.addTagSet(tags);
            dir.addTIFFField(new TIFFField(tags.getTag(33550), TIFFTag.TIFF_DOUBLE, 3, new double[] {pixel, pixel, 0}));
            dir.addTIFFField(new TIFFField(tags.getTag(33922), TIFFTag.TIFF_DOUBLE, 6,
                    new double[] {0, 0, 0, left, top, 0}));
            dir.addTIFFField(new TIFFField(tags.getTag(34735), TIFFTag.TIFF_SHORT, keys.length, keys));
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionType("Deflate");
            writer.write(null, new IIOImage(img, null, dir.getAsMetadata()), param);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }
}
