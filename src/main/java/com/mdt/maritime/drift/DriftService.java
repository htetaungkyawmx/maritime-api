package com.mdt.maritime.drift;

import com.mdt.maritime.drift.WeatherSource.Forecast;
import com.mdt.maritime.drift.WeatherSource.Place;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Predicts drift with wind and current along the way. Where the route will go is not known in advance, so it
 * first uses the forecast where the object was seen, then asks for the places the route passes and predicts again,
 * until the whole route has forecast nearby.
 */
@Service
@RequiredArgsConstructor
class DriftService {

    static final String ENTERED = "Entered by the operator; held constant";

    /** About the size of the current grid: closer points add little. */
    static final double SPACING_KM = 8;
    private static final double WALK_STEP_KM = 2;
    private static final int MAX_NEW_POINTS = 30;
    private static final int MAX_ROUNDS = 3;

    private final DriftModel model;
    private final WeatherSource weather;
    private final DriftEnsemble ensemble;

    record Outcome(DriftModel.Result result, String source, Spread spread) {
    }

    /** @param entered wind and current to hold constant, or null to look them up */
    Outcome predict(String label, double lat, double lon, double confidence, Instant seenAt, int hours, Conditions entered) {
        if (entered != null) {
            ConditionsField constant = ConditionsField.constant(entered);
            return withSpread(model.predict(label, lat, lon, confidence, constant, ENTERED, hours), ENTERED,
                    label, lat, lon, constant, seenAt, hours);
        }
        List<Place> asked = new ArrayList<>(List.of(new Place(lat, lon)));
        Forecast forecast = weather.hourly(asked, seenAt, hours);
        for (int round = 0; ; round++) {
            String source = describe(asked.size(), forecast.source());
            ForecastField field = new ForecastField(forecast);
            DriftModel.Result result = model.predict(label, lat, lon, confidence, field, source, hours);
            List<Place> missing = uncovered(result.path(), asked);
            if (missing.isEmpty() || round == MAX_ROUNDS) {
                return withSpread(result, source, label, lat, lon, field, seenAt, hours);
            }
            forecast = forecast.plus(weather.hourly(missing, seenAt, hours));
            asked.addAll(missing);
        }
    }

    /** Adds the many varied runs; seeded by the sighting so the same request gives the same answer. */
    private Outcome withSpread(DriftModel.Result result, String source, String label, double lat, double lon,
                               ConditionsField field, Instant seenAt, int hours) {
        Spread spread = ensemble.run(label, lat, lon, field, hours, Objects.hash(label, lat, lon, seenAt, hours));
        return new Outcome(result.with(DriftEnsemble.describe(spread)), source, spread);
    }

    private static String describe(int points, String provider) {
        String where = points == 1 ? "where it was seen" : "at " + points + " points along the route";
        return "Hourly forecast " + where + ", from " + provider;
    }

    /** Places on the route farther than {@link #SPACING_KM} from every place already asked about. */
    static List<Place> uncovered(List<DriftPoint> path, List<Place> asked) {
        List<Place> known = new ArrayList<>(asked);
        List<Place> missing = new ArrayList<>();
        for (int i = 1; i < path.size() && missing.size() < MAX_NEW_POINTS; i++) {
            DriftPoint a = path.get(i - 1);
            DriftPoint b = path.get(i);
            int parts = Math.max(1, (int) Math.ceil(ForecastField.km(a.lat(), a.lon(), b.lat(), b.lon()) / WALK_STEP_KM));
            for (int p = 1; p <= parts && missing.size() < MAX_NEW_POINTS; p++) {
                double f = (double) p / parts;
                double dLon = b.lon() - a.lon();
                dLon = dLon > 180 ? dLon - 360 : dLon < -180 ? dLon + 360 : dLon;
                double lon = a.lon() + f * dLon;
                Place here = new Place(a.lat() + f * (b.lat() - a.lat()), lon > 180 ? lon - 360 : lon < -180 ? lon + 360 : lon);
                if (known.stream().allMatch(k -> ForecastField.km(k.lat(), k.lon(), here.lat(), here.lon()) > SPACING_KM)) {
                    known.add(here);
                    missing.add(here);
                }
            }
        }
        return missing;
    }
}
