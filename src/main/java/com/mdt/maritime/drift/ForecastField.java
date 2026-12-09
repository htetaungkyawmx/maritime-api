package com.mdt.maritime.drift;

import com.mdt.maritime.drift.WeatherSource.Forecast;
import com.mdt.maritime.drift.WeatherSource.Series;
import java.util.List;

/** Fills in wind and current between forecast grid cells, weighting the three nearest cells by closeness. */
final class ForecastField implements ConditionsField {

    private static final int NEAREST = 3;
    private static final double SAME_PLACE_KM = 0.1;

    private final List<Series> wind;
    private final List<Series> current;

    ForecastField(Forecast forecast) {
        if (forecast.wind().isEmpty() || forecast.current().isEmpty()) {
            throw new IllegalArgumentException("A forecast needs at least one wind and one current cell");
        }
        this.wind = forecast.wind();
        this.current = forecast.current();
    }

    @Override
    public Conditions at(double lat, double lon, int hour) {
        double[] w = blend(wind, lat, lon, hour);
        double[] c = blend(current, lat, lon, hour);
        return Conditions.fromMotion(w[0], w[1], c[0], c[1]);
    }

    /** The {@link #NEAREST} closest cells, found in one pass: this runs for every step of every drift run. */
    private static double[] blend(List<Series> cells, double lat, double lon, int hour) {
        Series[] near = new Series[NEAREST];
        double[] km = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        for (Series s : cells) {
            double d = km(lat, lon, s.cell().lat(), s.cell().lon());
            for (int i = 0; i < NEAREST; i++) {
                if (d < km[i]) {
                    System.arraycopy(km, i, km, i + 1, NEAREST - 1 - i);
                    System.arraycopy(near, i, near, i + 1, NEAREST - 1 - i);
                    km[i] = d;
                    near[i] = s;
                    break;
                }
            }
        }
        double east = 0;
        double north = 0;
        double total = 0;
        for (int i = 0; i < NEAREST && near[i] != null; i++) {
            int h = Math.min(hour, near[i].east().length - 1);
            if (km[i] < SAME_PLACE_KM) {
                return new double[] {near[i].east()[h], near[i].north()[h]};
            }
            double weight = 1 / (km[i] * km[i]);
            east += weight * near[i].east()[h];
            north += weight * near[i].north()[h];
            total += weight;
        }
        return new double[] {east / total, north / total};
    }

    /** Good enough over the few kilometres between grid cells. */
    static double km(double lat1, double lon1, double lat2, double lon2) {
        double dLon = lon2 - lon1;
        dLon = dLon > 180 ? dLon - 360 : dLon < -180 ? dLon + 360 : dLon;
        double east = dLon * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        return 111.195 * Math.hypot(east, lat2 - lat1);
    }
}
