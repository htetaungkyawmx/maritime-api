package com.mdt.maritime.drift;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public interface WeatherSource {

    /**
     * Hourly wind and current near each point, {@code hours} entries from the hour {@code start} falls in.
     * Wind and current come from different grids, so each part names the grid cell it was taken from.
     */
    Forecast hourly(List<Place> points, Instant start, int hours);

    /** Wind, waves, current and temperatures at one place, for the hour {@code at} falls in. */
    default SeaState seaState(Place place, Instant at) {
        throw new Unavailable("This weather source has no sea conditions");
    }

    /**
     * What the sea and air are like. A value the service has no data for is null. Speeds in m/s, heights and
     * visibility in m, temperatures in °C. Wind and waves are named by where they come FROM, current by where it goes.
     */
    record SeaState(Instant hour, Double windSpeedMps, Double windGustMps, Double windFromDeg, Double airTempC,
                    Double visibilityM, Double waveHeightM, Double wavePeriodS, Double waveFromDeg,
                    Double currentSpeedMps, Double currentTowardDeg, Double waterTempC, String source) {
    }

    record Place(double lat, double lon) {
    }

    /** How fast the air or water at one grid cell moves east and north, in m/s, hour by hour. */
    record Series(Place cell, double[] east, double[] north) {
    }

    /** @param source who provided the data: shown to the operator, and its licence requires the credit */
    record Forecast(List<Series> wind, List<Series> current, String source) {

        public Forecast {
            wind = byCell(wind);
            current = byCell(current);
        }

        Forecast plus(Forecast more) {
            List<Series> w = new ArrayList<>(wind);
            w.addAll(more.wind());
            List<Series> c = new ArrayList<>(current);
            c.addAll(more.current());
            return new Forecast(w, c, source);
        }

        /** Nearby points often fall in the same grid cell; keep each cell once. */
        private static List<Series> byCell(List<Series> series) {
            Map<Place, Series> cells = new LinkedHashMap<>();
            series.forEach(s -> cells.putIfAbsent(s.cell(), s));
            return List.copyOf(cells.values());
        }
    }

    class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }
}
