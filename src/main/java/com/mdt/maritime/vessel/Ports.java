package com.mdt.maritime.vessel;

import com.mdt.maritime.common.LandMask;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Places to name a ship's port calls by, from resources/geo/ports.csv.gz (see its README): harbours first, then
 * UN/LOCODE ports, then towns. A harbour or port whose position has no sea within {@link #INLAND_KM} is left out:
 * both lists hold some that are plainly wrong.
 */
@Component
class Ports {

    enum Kind { HARBOUR, PORT, TOWN }

    record Place(Kind kind, String id, String name, double lat, double lon) {

        /** "Frederikshavn Port", "Kobenhavn (UN/LOCODE DKCPH)", "Skagen" */
        String label() {
            return kind == Kind.PORT ? "%s (UN/LOCODE %s)".formatted(name, id) : name;
        }
    }

    /** How far from a stop each kind of place may be to name it, in km. */
    static double reachKm(Kind kind) {
        return kind == Kind.HARBOUR ? 3 : 5;
    }

    static final double INLAND_KM = 3;
    private static final double CELL_DEG = 0.1;

    private final List<Place> places;
    private final LandMask land;
    private volatile Map<Long, List<Place>> cells;

    @Autowired
    Ports(LandMask land) {
        this(read(), land);
    }

    Ports(List<Place> places, LandMask land) {
        this.places = places;
        this.land = land;
    }

    /** The place a stop here is named by: the nearest harbour within reach, else the nearest port, else town. */
    Optional<Place> near(double lat, double lon) {
        Map<Long, List<Place>> grid = grid();
        Place best = null;
        double bestKm = 0;
        int row = (int) Math.floor(lat / CELL_DEG);
        int col = (int) Math.floor(lon / CELL_DEG);
        for (int r = row - 1; r <= row + 1; r++) {
            for (int c = col - 1; c <= col + 1; c++) {
                for (Place p : grid.getOrDefault(key(r, c), List.of())) {
                    double km = TrackAnalyser.km(lat, lon, p.lat(), p.lon());
                    boolean better = best == null || p.kind().ordinal() < best.kind().ordinal()
                            || p.kind() == best.kind() && km < bestKm;
                    if (km <= reachKm(p.kind()) && better) {
                        best = p;
                        bestKm = km;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** Built on first use: checking every harbour against the coastline takes a moment. */
    private Map<Long, List<Place>> grid() {
        Map<Long, List<Place>> grid = cells;
        if (grid == null) {
            synchronized (this) {
                if (cells == null) {
                    Map<Long, List<Place>> built = new HashMap<>();
                    for (Place p : places) {
                        if (p.kind() == Kind.TOWN || !inland(p.lat(), p.lon(), land)) {
                            built.computeIfAbsent(key((int) Math.floor(p.lat() / CELL_DEG), (int) Math.floor(p.lon() / CELL_DEG)),
                                    k -> new ArrayList<>()).add(p);
                        }
                    }
                    cells = built;
                }
                grid = cells;
            }
        }
        return grid;
    }

    /** On land, with no sea within {@link #INLAND_KM} in 16 directions: no harbour can be there. */
    static boolean inland(double lat, double lon, LandMask land) {
        if (!land.isLand(lat, lon)) {
            return false;
        }
        for (double r = 1; r <= INLAND_KM; r++) {
            for (int k = 0; k < 16; k++) {
                double bearing = Math.toRadians(k * 22.5);
                double dLat = r * Math.cos(bearing) / 111.195;
                double dLon = r * Math.sin(bearing) / (111.195 * Math.cos(Math.toRadians(lat)));
                if (!land.isLand(lat + dLat, lon + dLon)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long key(int row, int col) {
        return row * 10_000L + col;
    }

    private static List<Place> read() {
        List<Place> out = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                new ClassPathResource("geo/ports.csv.gz").getInputStream()), StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String[] f = line.split(",");
                if (f.length == 5) {
                    out.add(new Place(Kind.valueOf(f[0]), f[1], f[2], Double.parseDouble(f[3]), Double.parseDouble(f[4])));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read geo/ports.csv.gz", e);
        }
        return out;
    }
}
