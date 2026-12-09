package com.mdt.maritime.drift;

import com.mdt.maritime.ai.Explanation.Factor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Runs the drift {@link #RUNS} times with wind, current, leeway and start position nudged within their likely
 * errors, and outlines where the runs are at each hour.
 *
 * <p>The error sizes were fitted to 248 starts of NOAA drifting buoys in the western Pacific, September and October
 * 2022: there the area for half the runs held the real buoy about half the time, and the area for nine tenths about
 * nine times in ten (see the README). Other seas, near coasts and in storms they may be off. Not tested for a real
 * rescue.
 */
@Component
class DriftEnsemble {

    static final int RUNS = 500;
    /** Enough to see the shape of the cloud without making every answer large. */
    static final int SHOWN = 150;

    /**
     * How much each run's inputs are nudged.
     *
     * @param windSpeed    share of wind speed, as one standard deviation
     * @param currentSpeed share of current speed
     * @param leeway       share of the object's leeway
     * @param eddyMps      eddies and tides too small for the forecast grid, in m/s
     * @param eddyMemory   how much of the last hour's eddy is left in the next, 0 to 1
     * @param startM       how far off the position read from the picture may be
     */
    record Errors(double windSpeed, double windTurnDeg, double currentSpeed, double currentTurnDeg, double leeway,
                  double eddyMps, double eddyMemory, double startM) {
        /**
         * Fitted to real buoys with DriftHindcast. The forecast current is wrong by about 0.15 m/s in a way that lasts
         * for days (0.98 of it is left an hour later), more than short eddies: with 0.1 m/s lasting a few hours, the
         * nine-tenths area held the buoy only about half the time.
         */
        static final Errors DEFAULT = new Errors(0.15, 10, 0.2, 12, 0.3, 0.15, 0.98, 200);
    }

    private static final double METRES_PER_DEGREE = 111_195;

    private final DriftModel model;
    private final Errors errors;

    @Autowired
    DriftEnsemble(DriftModel model) {
        this(model, Errors.DEFAULT);
    }

    DriftEnsemble(DriftModel model, Errors errors) {
        this.model = model;
        this.errors = errors;
    }

    /** @param seed the same seed gives the same runs, so a prediction can be repeated */
    Spread run(String label, double lat, double lon, ConditionsField field, int hours, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        double[][] lats = new double[hours + 1][RUNS];
        double[][] lons = new double[hours + 1][RUNS];
        int[] ashoreBy = new int[hours + 1];
        for (int r = 0; r < RUNS; r++) {
            double leeway = DriftModel.leewayShare(label) * Math.max(0.2, 1 + errors.leeway() * random.nextGaussian());
            double startLat = lat + errors.startM() * random.nextGaussian() / METRES_PER_DEGREE;
            double startLon = lon + errors.startM() * random.nextGaussian()
                    / (METRES_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat))));
            DriftModel.Track t = model.track(startLat, startLon, leeway, nudged(field, random, hours, errors), hours, null);
            for (int h = 0; h <= hours; h++) {
                lats[h][r] = t.lat()[h];
                lons[h][r] = t.lon()[h];
                if (t.ashoreHour() != null && t.ashoreHour() <= h) {
                    ashoreBy[h]++;
                }
            }
        }

        List<Spread.Hour> result = new ArrayList<>();
        for (int h = 0; h <= hours; h++) {
            List<Zones.Zone> zones = Zones.of(lats[h], lons[h], 0.5, 0.9);
            List<List<Double>> points = new ArrayList<>();
            for (int r = 0; r < SHOWN; r++) {
                points.add(List.of(Math.round(lons[h][r] * 1e4) / 1e4, Math.round(lats[h][r] * 1e4) / 1e4));
            }
            result.add(new Spread.Hour(h, zones.get(0).areaKm2(), zones.get(1).areaKm2(),
                    Math.round(1000.0 * ashoreBy[h] / RUNS) / 1000.0, zones.get(0).rings(), zones.get(1).rings(), points));
        }
        return new Spread(RUNS, result);
    }

    /** One run's wind and current: the forecast turned and scaled by a fixed error, plus a slowly changing eddy. */
    private static ConditionsField nudged(ConditionsField field, SplittableRandom random, int hours, Errors e) {
        double windScale = Math.max(0, 1 + e.windSpeed() * random.nextGaussian());
        double windTurn = e.windTurnDeg() * random.nextGaussian();
        double currentScale = Math.max(0, 1 + e.currentSpeed() * random.nextGaussian());
        double currentTurn = e.currentTurnDeg() * random.nextGaussian();
        double[] eddyEast = new double[Math.max(1, hours)];
        double[] eddyNorth = new double[eddyEast.length];
        double fresh = e.eddyMps() * Math.sqrt(1 - e.eddyMemory() * e.eddyMemory());
        eddyEast[0] = e.eddyMps() * random.nextGaussian();
        eddyNorth[0] = e.eddyMps() * random.nextGaussian();
        for (int h = 1; h < eddyEast.length; h++) {
            eddyEast[h] = e.eddyMemory() * eddyEast[h - 1] + fresh * random.nextGaussian();
            eddyNorth[h] = e.eddyMemory() * eddyNorth[h - 1] + fresh * random.nextGaussian();
        }
        return (lat, lon, hour) -> {
            Conditions c = field.at(lat, lon, hour);
            int h = Math.min(hour, eddyEast.length - 1);
            double toward = Math.toRadians(c.currentTowardDeg() + currentTurn);
            double east = currentScale * c.currentSpeedMps() * Math.sin(toward) + eddyEast[h];
            double north = currentScale * c.currentSpeedMps() * Math.cos(toward) + eddyNorth[h];
            double towardDeg = Math.toDegrees(Math.atan2(east, north));
            return new Conditions(windScale * c.windSpeedMps(), c.windFromDeg() + windTurn,
                    Math.hypot(east, north), towardDeg < 0 ? towardDeg + 360 : towardDeg);
        };
    }

    /** One line for the explanation: how big the search areas are at the end, and how many runs reach shore. */
    static Factor describe(Spread spread) {
        Spread.Hour last = spread.hours().getLast();
        String text = String.format(Locale.ROOT,
                "%d runs with wind, current, leeway and start varied: after %d h half are within %.1f km² and 90%% within %.1f km²",
                spread.runs(), last.hour(), last.area50Km2(), last.area90Km2());
        if (last.ashoreShare() > 0) {
            text += String.format(Locale.ROOT, "; %.0f%% reach shore", 100 * last.ashoreShare());
        }
        return new Factor("spread", text);
    }
}
