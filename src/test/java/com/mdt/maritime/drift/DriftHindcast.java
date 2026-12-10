package com.mdt.maritime.drift;

import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.config.MaritimeProperties;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Checks the drift prediction against where real drifting buoys went. Not a unit test: it needs a buoy file and the
 * internet, and takes a few minutes.
 *
 * <p>The buoys are from NOAA's Global Drifter Program, hourly quality-controlled positions:
 * {@code https://erddap.aoml.noaa.gov/gdp/erddap/tabledap/drifter_hourly_qc.csv?ID,time,latitude,longitude,drogue_lost_date&...}.
 * A buoy that still has its drogue (a sea anchor about 15 m down) moves with the water; one that has lost it floats
 * at the surface and is also pushed a little by the wind, much like a person in the water.
 *
 * <p>From each start it predicts {@link #HOURS} hours ahead with the same code the server uses, then measures how far
 * the predicted path is from the real buoy, and whether the buoy is inside the areas meant to hold half and nine
 * tenths of the runs. Wind comes from Open-Meteo's archive of past forecasts (the live forecast only reaches back
 * about three months); currents from the same Open-Meteo marine model the server uses. Forecasts are kept in a cache
 * folder, so a second run with changed settings does not ask Open-Meteo again.
 *
 * <p>Usage: {@code DriftHindcast <buoys.csv> <out.csv> <cache-dir> [max starts] [sweep]}. With {@code sweep} it also
 * tries other error sizes for the many varied runs: it picks them on every other start and reports them on the rest.
 */
public final class DriftHindcast {

    static final int HOURS = 48;
    static final int[] CHECK_HOURS = {6, 12, 24, 48};
    /** Starts on the same buoy this far apart, so they say something different. */
    static final int GAP_HOURS = 120;
    /** Buoys are often put in the water in pairs; a start this close to another one adds little. */
    static final double SAME_START_KM = 25;
    static final double[] SHARES = {0, 0.005, 0.01, 0.02, 0.03};
    static final int THREADS = 3;
    /** The error sizes before they were fitted, to show the difference. */
    static final DriftEnsemble.Errors OLD = new DriftEnsemble.Errors(0.15, 10, 0.2, 12, 0.3, 0.1, 0.8, 200);

    private DriftHindcast() {
    }

    record Fix(Instant time, double lat, double lon) {
    }

    record Start(String buoy, boolean drogued, List<Fix> track) {
        Fix first() {
            return track.getFirst();
        }
    }

    public static void main(String[] args) throws Exception {
        Path buoys = Path.of(args[0]);
        Path out = Path.of(args[1]);
        Path cache = Path.of(args[2]);
        int max = args.length > 3 ? Integer.parseInt(args[3]) : Integer.MAX_VALUE;
        boolean sweep = args.length > 4 && args[4].equals("sweep");
        Files.createDirectories(cache);

        List<Start> starts = starts(Files.readAllLines(buoys), max);
        System.out.printf(Locale.ROOT, "%d starts: %d with drogue, %d without%n", starts.size(),
                starts.stream().filter(Start::drogued).count(), starts.stream().filter(s -> !s.drogued()).count());

        MaritimeProperties.Weather settings = new MaritimeProperties.Weather(true,
                "https://historical-forecast-api.open-meteo.com/v1/forecast",
                "https://historical-forecast-api.open-meteo.com/v1/forecast", "https://marine-api.open-meteo.com/v1/marine", null);
        Cached cached = new Cached(new OpenMeteo(RestClient.builder().build(), settings), cache);
        DriftModel model = new DriftModel(new Coastline());
        DriftEnsemble ensemble = new DriftEnsemble(model);

        List<String> rows = new ArrayList<>();
        rows.add("buoy,drogued,start,lat,lon,hour,travelled_km,error_km,stay_put_km,radius_km,in50,in90,area50_km2,area90_km2,"
                + Arrays.stream(SHARES).mapToObj(s -> "error_leeway_" + s).collect(Collectors.joining(",")));
        AtomicInteger done = new AtomicInteger();
        List<Case> cases = new ArrayList<>();
        // Open-Meteo answers in one to two seconds; a few starts at once keep it well under its rate limit
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<Optional<Checked>>> futures = new ArrayList<>();
        for (Start s : starts) {
            futures.add(pool.submit(() -> {
                Optional<Checked> c = check(s, model, ensemble, cached);
                if (done.incrementAndGet() % 20 == 0) {
                    System.out.println(done.get() + " done");
                }
                return c;
            }));
        }
        for (Future<Optional<Checked>> f : futures) {
            f.get().ifPresent(c -> {
                cases.add(c.used());
                rows.addAll(c.rows());
            });
        }
        pool.shutdown();
        Files.write(out, rows);
        summarise(rows);
        if (sweep) {
            sweep(model, cases);
        }
    }

    record Case(Start start, String label, ForecastField field) {
    }

    record Checked(Case used, List<String> rows) {
    }

    /** Predicts from one start as the server would, and measures it against where the buoy went. */
    static Optional<Checked> check(Start s, DriftModel model, DriftEnsemble ensemble, WeatherSource cached) {
        Recording weather = new Recording(cached);
        DriftService service = new DriftService(model, weather, ensemble);
        Fix a = s.first();
        String label = s.drogued() ? "drifter_buoy" : "person";
        DriftService.Outcome o;
        try {
            o = service.predict(label, a.lat(), a.lon(), 0.9, a.time(), HOURS, null);
        } catch (RuntimeException e) {
            System.out.println("skip " + s.buoy() + " " + a.time() + ": " + e.getMessage());
            return Optional.empty();
        }
        ForecastField field = new ForecastField(weather.all());
        double[][] byShare = new double[SHARES.length][];
        for (int i = 0; i < SHARES.length; i++) {
            DriftModel.Track t = model.track(a.lat(), a.lon(), SHARES[i], field, HOURS, null);
            byShare[i] = new double[HOURS + 1];
            for (int h : CHECK_HOURS) {
                Fix real = s.track().get(h);
                byShare[i][h] = ForecastField.km(t.lat()[h], t.lon()[h], real.lat(), real.lon());
            }
        }
        List<String> rows = new ArrayList<>();
        for (int h : CHECK_HOURS) {
            Fix real = s.track().get(h);
            DriftPoint p = o.result().path().get(h);
            Spread.Hour spread = o.spread().hours().get(h);
            StringBuilder row = new StringBuilder(String.format(Locale.ROOT,
                    "%s,%b,%s,%.4f,%.4f,%d,%.2f,%.2f,%.2f,%.2f,%b,%b,%.1f,%.1f", s.buoy(), s.drogued(), a.time(), a.lat(), a.lon(), h,
                    ForecastField.km(a.lat(), a.lon(), real.lat(), real.lon()),
                    ForecastField.km(p.lat(), p.lon(), real.lat(), real.lon()),
                    ForecastField.km(a.lat(), a.lon(), real.lat(), real.lon()), p.radiusKm(),
                    inside(spread.zone50(), real), inside(spread.zone90(), real), spread.area50Km2(), spread.area90Km2()));
            for (double[] e : byShare) {
                row.append(String.format(Locale.ROOT, ",%.2f", e[h]));
            }
            rows.add(row.toString());
        }
        return Optional.of(new Checked(new Case(s, label, field), rows));
    }

    /** Share of starts whose buoy is inside the half and nine-tenths areas, at each checked hour. */
    record Hit(int n, int[] in50, int[] in90) {
    }

    static Hit hits(DriftModel model, DriftEnsemble.Errors errors, List<Case> cases) {
        DriftEnsemble ensemble = new DriftEnsemble(model, errors);
        int[] in50 = new int[CHECK_HOURS.length];
        int[] in90 = new int[CHECK_HOURS.length];
        List<boolean[][]> each = cases.parallelStream().map(c -> {
            Fix a = c.start().first();
            Spread spread = ensemble.run(c.label(), a.lat(), a.lon(), c.field(), HOURS, a.time().getEpochSecond());
            boolean[][] r = new boolean[2][CHECK_HOURS.length];
            for (int i = 0; i < CHECK_HOURS.length; i++) {
                Spread.Hour h = spread.hours().get(CHECK_HOURS[i]);
                Fix real = c.start().track().get(CHECK_HOURS[i]);
                r[0][i] = inside(h.zone50(), real);
                r[1][i] = inside(h.zone90(), real);
            }
            return r;
        }).toList();
        for (boolean[][] r : each) {
            for (int i = 0; i < CHECK_HOURS.length; i++) {
                in50[i] += r[0][i] ? 1 : 0;
                in90[i] += r[1][i] ? 1 : 0;
            }
        }
        return new Hit(cases.size(), in50, in90);
    }

    /** How far the shares are from a half and nine tenths, summed over the checked hours. */
    static double miss(Hit h) {
        double miss = 0;
        for (int i = 0; i < CHECK_HOURS.length; i++) {
            miss += Math.abs(100.0 * h.in50()[i] / h.n() - 50) + Math.abs(100.0 * h.in90()[i] / h.n() - 90);
        }
        return miss;
    }

    static String describe(Hit h) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < CHECK_HOURS.length; i++) {
            text.append(String.format(Locale.ROOT, " %dh %3.0f%%/%3.0f%%", CHECK_HOURS[i],
                    100.0 * h.in50()[i] / h.n(), 100.0 * h.in90()[i] / h.n()));
        }
        return text.toString();
    }

    static void sweep(DriftModel model, List<Case> cases) {
        List<Case> pick = new ArrayList<>();
        List<Case> check = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            (i % 2 == 0 ? pick : check).add(cases.get(i));
        }
        DriftEnsemble.Errors base = DriftEnsemble.Errors.DEFAULT;
        System.out.println();
        System.out.println("Error sizes tried on " + pick.size() + " starts (in half area / in nine-tenths area):");
        DriftEnsemble.Errors best = base;
        double bestMiss = Double.MAX_VALUE;
        for (double eddy : new double[] {0.1, 0.15, 0.2, 0.25, 0.3}) {
            for (double memory : new double[] {0.8, 0.9, 0.95, 0.98, 0.99}) {
                for (double current : new double[] {0.2, 0.4}) {
                    for (double turn : new double[] {12, 25}) {
                        DriftEnsemble.Errors e = new DriftEnsemble.Errors(base.windSpeed(), base.windTurnDeg(), current, turn,
                                base.leeway(), eddy, memory, base.startM());
                        Hit h = hits(model, e, pick);
                        double miss = miss(h);
                        System.out.printf(Locale.ROOT, "eddy %.2f m/s memory %.2f current %.0f%% turn %2.0f°:%s  miss %.0f%n",
                                eddy, memory, current * 100, turn, describe(h), miss);
                        if (miss < bestMiss) {
                            bestMiss = miss;
                            best = e;
                        }
                    }
                }
            }
        }
        System.out.println();
        System.out.println("Best: " + best);
        System.out.println("Checked on the other " + check.size() + " starts:");
        System.out.println("  old: " + describe(hits(model, OLD, check)));
        System.out.println("  now: " + describe(hits(model, base, check)));
        System.out.println("  best:" + describe(hits(model, best, check)));
        for (boolean drogued : new boolean[] {true, false}) {
            List<Case> g = check.stream().filter(c -> c.start().drogued() == drogued).toList();
            System.out.println("  best, " + (drogued ? "with drogue" : "no drogue") + " (" + g.size() + "):" + describe(hits(model, best, g)));
        }
    }

    /** Hourly stretches of {@link #HOURS} hours with no gap, {@link #GAP_HOURS} apart, skipping drogue loss mid-way. */
    static List<Start> starts(List<String> lines, int max) {
        Map<String, List<String[]>> byBuoy = new LinkedHashMap<>();
        for (String line : lines.subList(2, lines.size())) {
            String[] f = line.split(",", -1);
            byBuoy.computeIfAbsent(f[0], k -> new ArrayList<>()).add(f);
        }
        List<Start> starts = new ArrayList<>();
        for (var e : byBuoy.entrySet()) {
            List<String[]> rows = e.getValue();
            for (int i = 0; i + HOURS < rows.size(); ) {
                List<Fix> track = new ArrayList<>();
                for (int h = 0; h <= HOURS; h++) {
                    String[] f = rows.get(i + h);
                    track.add(new Fix(Instant.parse(f[1]), Double.parseDouble(f[2]), Double.parseDouble(f[3])));
                }
                boolean hourly = Duration.between(track.getFirst().time(), track.getLast().time()).toHours() == HOURS;
                String lost = rows.get(i)[4];
                Instant lostAt = lost.isEmpty() ? Instant.MAX : Instant.parse(lost);
                boolean drogued = lostAt.isAfter(track.getLast().time());
                boolean steady = drogued || lostAt.isBefore(track.getFirst().time());
                Fix first = track.getFirst();
                boolean repeat = starts.stream().anyMatch(s -> Math.abs(Duration.between(s.first().time(), first.time()).toHours()) < 6
                        && ForecastField.km(s.first().lat(), s.first().lon(), first.lat(), first.lon()) < SAME_START_KM);
                if (hourly && steady && !repeat) {
                    starts.add(new Start(e.getKey(), drogued, track));
                    i += GAP_HOURS;
                } else {
                    i++;
                }
            }
        }
        return starts.size() > max ? starts.subList(0, max) : starts;
    }

    /** Whether a point is inside rings of [lon, lat], where a ring inside another is a hole (even-odd rule). */
    static boolean inside(List<List<List<Double>>> rings, Fix p) {
        boolean in = false;
        for (List<List<Double>> ring : rings) {
            for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
                double xi = ring.get(i).get(0), yi = ring.get(i).get(1);
                double xj = ring.get(j).get(0), yj = ring.get(j).get(1);
                if ((yi > p.lat()) != (yj > p.lat()) && p.lon() < (xj - xi) * (p.lat() - yi) / (yj - yi) + xi) {
                    in = !in;
                }
            }
        }
        return in;
    }

    static void summarise(List<String> rows) {
        List<String[]> data = rows.subList(1, rows.size()).stream().map(r -> r.split(",")).toList();
        System.out.println();
        System.out.println("group      hour   n  travelled  error  stay-put  in50  in90  area90  best leeway (median error km)");
        for (String group : List.of("true", "false")) {
            for (int h : CHECK_HOURS) {
                List<String[]> g = data.stream().filter(r -> r[1].equals(group) && Integer.parseInt(r[5]) == h).toList();
                if (g.isEmpty()) {
                    continue;
                }
                Map<Double, Double> byShare = new TreeMap<>();
                for (int i = 0; i < SHARES.length; i++) {
                    int col = 14 + i;
                    byShare.put(SHARES[i], median(g, col));
                }
                System.out.printf(Locale.ROOT, "%-9s %4d %4d %8.1f %7.1f %8.1f %5.0f%% %4.0f%% %7.0f  %s%n",
                        group.equals("true") ? "drogue" : "no drogue", h, g.size(), median(g, 6), median(g, 7), median(g, 8),
                        share(g, 10), share(g, 11), median(g, 13),
                        byShare.entrySet().stream().map(e -> String.format(Locale.ROOT, "%.1f%%:%.1f", e.getKey() * 100, e.getValue()))
                                .collect(Collectors.joining(" ")));
            }
        }
    }

    private static double median(List<String[]> rows, int col) {
        double[] v = rows.stream().mapToDouble(r -> Double.parseDouble(r[col])).sorted().toArray();
        return v.length % 2 == 1 ? v[v.length / 2] : (v[v.length / 2 - 1] + v[v.length / 2]) / 2;
    }

    private static double share(List<String[]> rows, int col) {
        return 100.0 * rows.stream().filter(r -> Boolean.parseBoolean(r[col])).count() / rows.size();
    }

    /** Keeps every forecast asked for during one prediction, to try other leeway shares on the same wind and current. */
    static final class Recording implements WeatherSource {
        private final WeatherSource inner;
        private Forecast all;

        Recording(WeatherSource inner) {
            this.inner = inner;
        }

        Forecast all() {
            return all;
        }

        @Override
        public Forecast hourly(List<Place> points, Instant start, int hours) {
            Forecast f = inner.hourly(points, start, hours);
            all = all == null ? f : all.plus(f);
            return f;
        }

        @Override
        public SeaState seaState(Place place, Instant at) {
            throw new UnsupportedOperationException();
        }
    }

    /** Keeps answers on disk, one file per question, as lines of: kind lat lon east... | north... */
    static final class Cached implements WeatherSource {
        private final WeatherSource inner;
        private final Path dir;

        Cached(WeatherSource inner, Path dir) {
            this.inner = inner;
            this.dir = dir;
        }

        @Override
        public Forecast hourly(List<Place> points, Instant start, int hours) {
            Path file = dir.resolve(key(points + "|" + start + "|" + hours) + ".txt");
            try {
                if (Files.exists(file)) {
                    return read(Files.readAllLines(file));
                }
                Forecast f = withRetry(points, start, hours);
                Files.write(file, write(f));
                return f;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        @Override
        public SeaState seaState(Place place, Instant at) {
            throw new UnsupportedOperationException();
        }

        /** Open-Meteo allows only so many places a minute; wait and ask again. */
        private Forecast withRetry(List<Place> points, Instant start, int hours) throws InterruptedException {
            for (int attempt = 1; ; attempt++) {
                try {
                    return inner.hourly(points, start, hours);
                } catch (RuntimeException e) {
                    if (attempt == 4 || e.getMessage() == null || !e.getMessage().contains("limit")) {
                        throw e;
                    }
                    Thread.sleep(65_000);
                }
            }
        }

        private static List<String> write(Forecast f) {
            List<String> lines = new ArrayList<>();
            lines.add(f.source());
            f.wind().forEach(s -> lines.add("W " + line(s)));
            f.current().forEach(s -> lines.add("C " + line(s)));
            return lines;
        }

        private static String line(Series s) {
            return s.cell().lat() + " " + s.cell().lon() + " " + join(s.east()) + " | " + join(s.north());
        }

        private static String join(double[] v) {
            return Arrays.stream(v).mapToObj(d -> Double.isNaN(d) ? "NaN" : Double.toString(d)).collect(Collectors.joining(" "));
        }

        private static Forecast read(List<String> lines) {
            List<Series> wind = new ArrayList<>();
            List<Series> current = new ArrayList<>();
            for (String line : lines.subList(1, lines.size())) {
                String[] halves = line.split(" \\| ");
                String[] head = halves[0].split(" ");
                double[] east = Arrays.stream(head, 3, head.length).mapToDouble(Double::parseDouble).toArray();
                double[] north = Arrays.stream(halves[1].split(" ")).mapToDouble(Double::parseDouble).toArray();
                Series s = new Series(new Place(Double.parseDouble(head[1]), Double.parseDouble(head[2])), east, north);
                (head[0].equals("W") ? wind : current).add(s);
            }
            return new Forecast(wind, current, lines.getFirst());
        }

        private static String key(String text) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
