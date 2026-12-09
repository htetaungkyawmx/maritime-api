package com.mdt.maritime.drift;

import com.mdt.maritime.ai.Explanation.Factor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Runs the drift {@link #RUNS} times with wind, current, leeway and start position nudged within their likely
 * errors, and outlines where the runs are at each hour.
 *
 * <p>The error sizes are rough guesses for a prototype. They are not calibrated against real drift data and must
 * not be used for a real rescue.
 */
@Component
@RequiredArgsConstructor
class DriftEnsemble {

    static final int RUNS = 500;
    /** Enough to see the shape of the cloud without making every answer large. */
    static final int SHOWN = 150;

    // Together these spread the runs by roughly 15% of the distance drifted, a little more than the 12.5% drift
    // error the IAMSAR manual plans with, since the forecast here is coarse.
    private static final double WIND_SPEED_ERROR = 0.15;
    private static final double WIND_TURN_DEG = 10;
    private static final double CURRENT_SPEED_ERROR = 0.2;
    private static final double CURRENT_TURN_DEG = 12;
    private static final double LEEWAY_ERROR = 0.3;
    /** Eddies and tides too small for the forecast grid; they change slowly from one hour to the next. */
    private static final double EDDY_MPS = 0.1;
    private static final double EDDY_MEMORY = 0.8;
    /** How far off the position read from the picture may be. */
    private static final double START_ERROR_M = 200;
    private static final double METRES_PER_DEGREE = 111_195;

    private final DriftModel model;

    /** @param seed the same seed gives the same runs, so a prediction can be repeated */
    Spread run(String label, double lat, double lon, ConditionsField field, int hours, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        double[][] lats = new double[hours + 1][RUNS];
        double[][] lons = new double[hours + 1][RUNS];
        int[] ashoreBy = new int[hours + 1];
        for (int r = 0; r < RUNS; r++) {
            double leeway = DriftModel.leewayShare(label) * Math.max(0.2, 1 + LEEWAY_ERROR * random.nextGaussian());
            double startLat = lat + START_ERROR_M * random.nextGaussian() / METRES_PER_DEGREE;
            double startLon = lon + START_ERROR_M * random.nextGaussian()
                    / (METRES_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat))));
            DriftModel.Track t = model.track(startLat, startLon, leeway, nudged(field, random, hours), hours, null);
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
    private static ConditionsField nudged(ConditionsField field, SplittableRandom random, int hours) {
        double windScale = Math.max(0, 1 + WIND_SPEED_ERROR * random.nextGaussian());
        double windTurn = WIND_TURN_DEG * random.nextGaussian();
        double currentScale = Math.max(0, 1 + CURRENT_SPEED_ERROR * random.nextGaussian());
        double currentTurn = CURRENT_TURN_DEG * random.nextGaussian();
        double[] eddyEast = new double[Math.max(1, hours)];
        double[] eddyNorth = new double[eddyEast.length];
        double fresh = EDDY_MPS * Math.sqrt(1 - EDDY_MEMORY * EDDY_MEMORY);
        eddyEast[0] = EDDY_MPS * random.nextGaussian();
        eddyNorth[0] = EDDY_MPS * random.nextGaussian();
        for (int h = 1; h < eddyEast.length; h++) {
            eddyEast[h] = EDDY_MEMORY * eddyEast[h - 1] + fresh * random.nextGaussian();
            eddyNorth[h] = EDDY_MEMORY * eddyNorth[h - 1] + fresh * random.nextGaussian();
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
