package com.mdt.maritime.common;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Tells land from sea, using the world coastline in resources/geo.
 *
 * <p>It looks due north from a point and counts coastlines: an odd number means the point is on land.
 */
@Component
public class Coastline implements LandMask {

    /** Same unit as the file, see tools/build_coastline.py */
    private static final int UNITS_PER_DEGREE = 100_000;
    private static final int UNITS_PER_BAND = UNITS_PER_DEGREE / 10;
    private static final int BANDS = 360 * UNITS_PER_DEGREE / UNITS_PER_BAND;

    /**
     * Coastline edges as x1, y1, x2, y2, grouped into narrow north-south bands, so that
     * a lookup checks about a thousand edges instead of three million.
     */
    private final int[][] bands = new int[BANDS][0];

    public Coastline() throws IOException {
        int[] used = new int[BANDS];
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                new ClassPathResource("geo/coastline.bin.gz").getInputStream()), 1 << 16))) {
            for (int points = in.readInt(); points > 0; points = in.readInt()) {
                int x = in.readInt();
                int y = in.readInt();
                for (int i = 1; i < points; i++) {
                    int nextX = x + in.readInt();
                    int nextY = y + in.readInt();
                    addEdge(used, x, y, nextX, nextY);
                    x = nextX;
                    y = nextY;
                }
            }
        }
        for (int b = 0; b < BANDS; b++) {
            bands[b] = Arrays.copyOf(bands[b], used[b]);
        }
    }

    @Override
    public boolean isLand(double lat, double lon) {
        double x = (lon - 360 * Math.floor((lon + 180) / 360)) * UNITS_PER_DEGREE;
        double y = lat * UNITS_PER_DEGREE;
        int[] e = bands[band((int) Math.floor(x))];
        boolean land = false;
        for (int i = 0; i < e.length; i += 4) {
            int x1 = e[i];
            int x2 = e[i + 2];
            boolean crossesMeridian = x1 <= x != x2 <= x;
            if (crossesMeridian && e[i + 1] + (x - x1) / (x2 - x1) * (e[i + 3] - e[i + 1]) > y) {
                land = !land;
            }
        }
        return land;
    }

    private void addEdge(int[] used, int x1, int y1, int x2, int y2) {
        if (x1 == x2) {
            return; // runs north-south, so looking north never crosses it
        }
        for (int b = band(Math.min(x1, x2)); b <= band(Math.max(x1, x2)); b++) {
            if (used[b] == bands[b].length) {
                bands[b] = Arrays.copyOf(bands[b], Math.max(64, used[b] * 2));
            }
            bands[b][used[b]++] = x1;
            bands[b][used[b]++] = y1;
            bands[b][used[b]++] = x2;
            bands[b][used[b]++] = y2;
        }
    }

    private static int band(int x) {
        return Math.clamp(Math.floorDiv(x + 180 * UNITS_PER_DEGREE, UNITS_PER_BAND), 0, BANDS - 1);
    }
}
