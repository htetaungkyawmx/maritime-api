package com.mdt.maritime.drift;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.drift.WeatherSource.Forecast;
import com.mdt.maritime.drift.WeatherSource.Place;
import com.mdt.maritime.drift.WeatherSource.Series;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class DriftServiceTest {

    private static final Instant SEEN = Instant.parse("2026-12-09T03:35:00Z");

    /** Answers for exactly the places asked, and remembers each request. */
    private static class FakeWeather implements WeatherSource {
        final List<List<Place>> requests = new ArrayList<>();
        final Function<Place, double[]> currentAt;

        FakeWeather(Function<Place, double[]> currentAt) {
            this.currentAt = currentAt;
        }

        @Override
        public Forecast hourly(List<Place> points, Instant start, int hours) {
            requests.add(List.copyOf(points));
            List<Series> wind = new ArrayList<>();
            List<Series> current = new ArrayList<>();
            for (Place p : points) {
                double[] c = currentAt.apply(p);
                wind.add(new Series(p, new double[hours], new double[hours]));
                current.add(new Series(p, filled(hours, c[0]), filled(hours, c[1])));
            }
            return new Forecast(wind, current, "Fake");
        }

        private static double[] filled(int n, double value) {
            double[] a = new double[n];
            java.util.Arrays.fill(a, value);
            return a;
        }
    }

    private static DriftService service(WeatherSource weather) {
        DriftModel model = new DriftModel((lat, lon) -> false);
        return new DriftService(model, weather, new DriftEnsemble(model));
    }

    @Test
    void asksForPlacesAlongTheRouteAndStopsWhenItIsCovered() {
        FakeWeather weather = new FakeWeather(p -> new double[] {1, 0}); // 1 m/s east everywhere
        DriftService.Outcome o = service(weather).predict("person", 0, 100, 0.9, SEEN, 24, null);

        assertThat(weather.requests).hasSize(2); // the second route is the same, so nothing new to ask
        assertThat(weather.requests.getFirst()).containsExactly(new Place(0, 100));
        List<Place> along = weather.requests.get(1);
        assertThat(along).hasSizeBetween(9, 11) // 86 km of route, a place every 8 km or so
                .allSatisfy(p -> assertThat(p.lat()).isZero())
                .allSatisfy(p -> assertThat(p.lon()).isBetween(100.07, 100.78));
        assertThat(o.source()).isEqualTo("Hourly forecast at " + (along.size() + 1) + " points along the route, from Fake");
        assertThat(o.result().explanation().factors().getFirst().value()).isEqualTo(o.source());
    }

    @Test
    void theRouteFollowsWhatItFindsAlongTheWay() {
        // Flowing east near the start, north farther east: only visible once the route has been looked up.
        FakeWeather weather = new FakeWeather(p -> p.lon() < 100.15 ? new double[] {1, 0} : new double[] {0, 1});
        DriftService.Outcome o = service(weather).predict("person", 0, 100, 0.9, SEEN, 24, null);

        DriftPoint end = o.result().path().getLast();
        assertThat(end.lat()).isGreaterThan(0.2);
        assertThat(end.lon()).isLessThan(100.4);
        assertThat(weather.requests).hasSizeGreaterThan(2);
    }

    @Test
    void enteredValuesNeedNoLookUp() {
        FakeWeather weather = new FakeWeather(p -> new double[] {1, 0});
        DriftService.Outcome o = service(weather).predict("person", 0, 100, 0.9, SEEN, 6, new Conditions(0, 0, 1, 0));
        assertThat(weather.requests).isEmpty();
        assertThat(o.source()).isEqualTo(DriftService.ENTERED);
        assertThat(o.result().used()).hasSize(6).containsOnly(new Conditions(0, 0, 1, 0));
    }

    @Test
    void aRouteThatStaysCloseNeedsOneLookUp() {
        FakeWeather weather = new FakeWeather(p -> new double[] {0.05, 0});
        DriftService.Outcome o = service(weather).predict("person", 0, 100, 0.9, SEEN, 6, null);
        assertThat(weather.requests).hasSize(1);
        assertThat(o.source()).isEqualTo("Hourly forecast where it was seen, from Fake");
    }
}
