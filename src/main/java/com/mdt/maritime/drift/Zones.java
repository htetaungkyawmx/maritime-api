package com.mdt.maritime.drift;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The smallest areas that hold a given share of a cloud of points. The points are spread into a smoothed density
 * grid; the area holding share p is where the density is at least the density at all but (1 - p) of the points.
 * Outlines follow that density level (marching squares), so a cloud split in two by an island gets two outlines.
 */
final class Zones {

    /** @param rings outlines as rings of [lon, lat]; a ring inside another is a hole */
    record Zone(double areaKm2, List<List<List<Double>>> rings) {
    }

    private static final double METRES_PER_DEGREE = 111_195;
    /** Narrower than this and the outline would claim more precision than the coastline and forecast have. */
    private static final double MIN_BANDWIDTH_M = 100;
    private static final int MAX_CELLS = 240;

    private Zones() {
    }

    static List<Zone> of(double[] lat, double[] lon, double... shares) {
        int n = lat.length;
        double lat0 = lat[0];
        double lon0 = lon[0];
        double metresPerDegreeLon = METRES_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat0)));
        double[] x = new double[n];
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            double dLon = lon[i] - lon0;
            dLon = dLon > 180 ? dLon - 360 : dLon < -180 ? dLon + 360 : dLon;
            x[i] = dLon * metresPerDegreeLon;
            y[i] = (lat[i] - lat0) * METRES_PER_DEGREE;
        }

        // Silverman's rule for two dimensions, with the robust spread so a cloud in two parts is not over-smoothed.
        double shrink = Math.pow(n, -1.0 / 6);
        double hx = Math.max(MIN_BANDWIDTH_M, spread(x) * shrink);
        double hy = Math.max(MIN_BANDWIDTH_M, spread(y) * shrink);
        double minX = Arrays.stream(x).min().orElseThrow() - 3 * hx;
        double minY = Arrays.stream(y).min().orElseThrow() - 3 * hy;
        double width = Arrays.stream(x).max().orElseThrow() + 3 * hx - minX;
        double height = Arrays.stream(y).max().orElseThrow() + 3 * hy - minY;
        double cell = Math.max(Math.min(hx, hy) / 2, Math.max(width, height) / MAX_CELLS);
        int nx = (int) Math.ceil(width / cell) + 1;
        int ny = (int) Math.ceil(height / cell) + 1;

        double[][] grid = new double[nx][ny];
        for (int i = 0; i < n; i++) {
            splat(grid, (x[i] - minX) / cell, (y[i] - minY) / cell);
        }
        grid = blur(grid, hx / cell, hy / cell);

        double[] atPoints = new double[n];
        for (int i = 0; i < n; i++) {
            atPoints[i] = sample(grid, (x[i] - minX) / cell, (y[i] - minY) / cell);
        }
        Arrays.sort(atPoints);

        List<Zone> zones = new ArrayList<>();
        for (double share : shares) {
            double level = atPoints[Math.min(n - 1, (int) Math.floor((1 - share) * n))];
            int inside = 0;
            for (double[] column : grid) {
                for (double v : column) {
                    inside += v >= level ? 1 : 0;
                }
            }
            List<List<List<Double>>> rings = new ArrayList<>();
            for (List<double[]> ring : contour(grid, level)) {
                List<List<Double>> lonLat = new ArrayList<>();
                for (double[] p : simplify(ring, 0.5)) {
                    double gx = minX + p[0] * cell;
                    double gy = minY + p[1] * cell;
                    double lonAt = lon0 + gx / metresPerDegreeLon;
                    lonAt = lonAt > 180 ? lonAt - 360 : lonAt < -180 ? lonAt + 360 : lonAt;
                    lonLat.add(List.of(round(lonAt), round(lat0 + gy / METRES_PER_DEGREE)));
                }
                rings.add(lonLat);
            }
            zones.add(new Zone(Math.round(inside * cell * cell / 1e4) / 100.0, rings));
        }
        return zones;
    }

    /** The smaller of the standard deviation and the spread of the middle half, as Silverman suggests. */
    private static double spread(double[] v) {
        double mean = Arrays.stream(v).average().orElse(0);
        double sd = Math.sqrt(Arrays.stream(v).map(a -> (a - mean) * (a - mean)).sum() / v.length);
        double[] sorted = v.clone();
        Arrays.sort(sorted);
        double iqr = (sorted[3 * v.length / 4] - sorted[v.length / 4]) / 1.349;
        return iqr > 0 ? Math.min(sd, iqr) : sd;
    }

    /** Shares one point among the four grid nodes around it. */
    private static void splat(double[][] grid, double gx, double gy) {
        int i = (int) Math.floor(gx);
        int j = (int) Math.floor(gy);
        double fx = gx - i;
        double fy = gy - j;
        add(grid, i, j, (1 - fx) * (1 - fy));
        add(grid, i + 1, j, fx * (1 - fy));
        add(grid, i, j + 1, (1 - fx) * fy);
        add(grid, i + 1, j + 1, fx * fy);
    }

    private static void add(double[][] grid, int i, int j, double w) {
        if (i >= 0 && j >= 0 && i < grid.length && j < grid[0].length) {
            grid[i][j] += w;
        }
    }

    private static double sample(double[][] grid, double gx, double gy) {
        int i = (int) Math.floor(gx);
        int j = (int) Math.floor(gy);
        double fx = gx - i;
        double fy = gy - j;
        return (1 - fx) * (1 - fy) * at(grid, i, j) + fx * (1 - fy) * at(grid, i + 1, j)
                + (1 - fx) * fy * at(grid, i, j + 1) + fx * fy * at(grid, i + 1, j + 1);
    }

    /** Zero outside the grid, so every outline closes. */
    private static double at(double[][] grid, int i, int j) {
        return i >= 0 && j >= 0 && i < grid.length && j < grid[0].length ? grid[i][j] : 0;
    }

    /** Gaussian smoothing, done along x and then along y. */
    private static double[][] blur(double[][] grid, double sigmaX, double sigmaY) {
        int nx = grid.length;
        int ny = grid[0].length;
        double[] kx = kernel(sigmaX);
        double[] ky = kernel(sigmaY);
        int rx = kx.length / 2;
        int ry = ky.length / 2;
        double[][] once = new double[nx][ny];
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < ny; j++) {
                double sum = 0;
                for (int k = -rx; k <= rx; k++) {
                    sum += kx[k + rx] * at(grid, i + k, j);
                }
                once[i][j] = sum;
            }
        }
        double[][] twice = new double[nx][ny];
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < ny; j++) {
                double sum = 0;
                for (int k = -ry; k <= ry; k++) {
                    sum += ky[k + ry] * at(once, i, j + k);
                }
                twice[i][j] = sum;
            }
        }
        return twice;
    }

    private static double[] kernel(double sigma) {
        int r = (int) Math.ceil(3 * sigma);
        double[] k = new double[2 * r + 1];
        double total = 0;
        for (int i = -r; i <= r; i++) {
            k[i + r] = Math.exp(-0.5 * i * i / (sigma * sigma));
            total += k[i + r];
        }
        for (int i = 0; i < k.length; i++) {
            k[i] /= total;
        }
        return k;
    }

    // Corners of a square: 1 = (i, j), 2 = (i+1, j), 4 = (i+1, j+1), 8 = (i, j+1).
    // Sides: 0 = bottom (i,j)-(i+1,j), 1 = right (i+1,j)-(i+1,j+1), 2 = top (i,j+1)-(i+1,j+1), 3 = left (i,j)-(i,j+1).
    private static final int[][] SIDES = {
        {}, {3, 0}, {0, 1}, {3, 1}, {1, 2}, null, {0, 2}, {3, 2},
        {2, 3}, {0, 2}, null, {1, 2}, {3, 1}, {0, 1}, {3, 0}, {},
    };

    /** Closed outlines, in grid units, of where the grid is at least {@code level}. */
    private static List<List<double[]>> contour(double[][] grid, double level) {
        int nx = grid.length;
        int ny = grid[0].length;
        Map<Long, List<Long>> links = new HashMap<>();
        Map<Long, double[]> where = new HashMap<>();
        for (int i = -1; i < nx; i++) {
            for (int j = -1; j < ny; j++) {
                int index = (at(grid, i, j) >= level ? 1 : 0) | (at(grid, i + 1, j) >= level ? 2 : 0)
                        | (at(grid, i + 1, j + 1) >= level ? 4 : 0) | (at(grid, i, j + 1) >= level ? 8 : 0);
                int[] sides = SIDES[index];
                if (sides == null) { // a saddle: the middle decides which corners join
                    double middle = (at(grid, i, j) + at(grid, i + 1, j) + at(grid, i + 1, j + 1) + at(grid, i, j + 1)) / 4;
                    boolean joined = middle >= level;
                    sides = index == 5 ? (joined ? new int[] {0, 1, 2, 3} : new int[] {3, 0, 1, 2})
                            : (joined ? new int[] {3, 0, 1, 2} : new int[] {0, 1, 2, 3});
                }
                for (int s = 0; s < sides.length; s += 2) {
                    long a = edge(grid, i, j, sides[s], level, where);
                    long b = edge(grid, i, j, sides[s + 1], level, where);
                    links.computeIfAbsent(a, k -> new ArrayList<>(2)).add(b);
                    links.computeIfAbsent(b, k -> new ArrayList<>(2)).add(a);
                }
            }
        }

        List<List<double[]>> rings = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (long first : links.keySet()) {
            if (!seen.add(first)) {
                continue;
            }
            List<double[]> ring = new ArrayList<>(List.of(where.get(first)));
            long previous = first;
            long current = links.get(first).getFirst();
            while (current != first && seen.add(current)) {
                ring.add(where.get(current));
                List<Long> next = links.get(current);
                long step = next.get(0) == previous ? next.get(1) : next.get(0);
                previous = current;
                current = step;
            }
            ring.add(ring.getFirst());
            if (ring.size() >= 4) {
                rings.add(ring);
            }
        }
        return rings;
    }

    /** Names the side of square (i, j) by the grid edge it lies on, and records where the level crosses it. */
    private static long edge(double[][] grid, int i, int j, int side, double level, Map<Long, double[]> where) {
        int ei = side == 1 ? i + 1 : i;
        int ej = side == 2 ? j + 1 : j;
        boolean vertical = side == 1 || side == 3;
        long id = (((long) (ei + 2) << 32) | (ej + 2)) * 2 + (vertical ? 1 : 0);
        where.computeIfAbsent(id, k -> {
            double v0 = at(grid, ei, ej);
            double v1 = vertical ? at(grid, ei, ej + 1) : at(grid, ei + 1, ej);
            double f = v1 == v0 ? 0.5 : Math.clamp((level - v0) / (v1 - v0), 0, 1);
            return vertical ? new double[] {ei, ej + f} : new double[] {ei + f, ej};
        });
        return id;
    }

    /** Douglas–Peucker: drops points that lie within {@code tolerance} of the line through their neighbours. */
    private static List<double[]> simplify(List<double[]> ring, double tolerance) {
        boolean[] keep = new boolean[ring.size()];
        keep[0] = true;
        keep[ring.size() - 1] = true;
        // A closed ring starts and ends at the same point, so split it at the point farthest from the start.
        int far = 0;
        for (int i = 1; i < ring.size(); i++) {
            if (dist(ring.get(i), ring.getFirst()) > dist(ring.get(far), ring.getFirst())) {
                far = i;
            }
        }
        keep[far] = true;
        mark(ring, 0, far, tolerance, keep);
        mark(ring, far, ring.size() - 1, tolerance, keep);
        List<double[]> kept = new ArrayList<>();
        for (int i = 0; i < ring.size(); i++) {
            if (keep[i]) {
                kept.add(ring.get(i));
            }
        }
        return kept;
    }

    private static void mark(List<double[]> ring, int from, int to, double tolerance, boolean[] keep) {
        if (to - from < 2) {
            return;
        }
        double[] a = ring.get(from);
        double[] b = ring.get(to);
        int worst = -1;
        double worstDistance = tolerance;
        for (int i = from + 1; i < to; i++) {
            double d = lineDistance(ring.get(i), a, b);
            if (d > worstDistance) {
                worst = i;
                worstDistance = d;
            }
        }
        if (worst >= 0) {
            keep[worst] = true;
            mark(ring, from, worst, tolerance, keep);
            mark(ring, worst, to, tolerance, keep);
        }
    }

    private static double lineDistance(double[] p, double[] a, double[] b) {
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double length = Math.hypot(dx, dy);
        return length == 0 ? dist(p, a) : Math.abs(dx * (a[1] - p[1]) - dy * (a[0] - p[0])) / length;
    }

    private static double dist(double[] p, double[] q) {
        return Math.hypot(p[0] - q[0], p[1] - q[1]);
    }

    private static double round(double v) {
        return Math.round(v * 1e5) / 1e5;
    }
}
