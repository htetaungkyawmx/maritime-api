package com.mdt.maritime.drift;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.common.LandMask;
import java.util.List;
import org.junit.jupiter.api.Test;

class DriftEnsembleTest {

    private static final LandMask ALL_SEA = (lat, lon) -> false;
    /** Current east at 0.5 m/s, wind from the west at 6 m/s. */
    private static final ConditionsField STEADY = ConditionsField.constant(new Conditions(6, 270, 0.5, 90));

    private static Spread run(LandMask land, ConditionsField field, double lat, double lon, int hours) {
        return new DriftEnsemble(new DriftModel(land)).run("life_raft", lat, lon, field, hours, 42);
    }

    @Test
    void searchAreasGrowWithTime() {
        List<Spread.Hour> hours = run(ALL_SEA, STEADY, 0, 100, 24).hours();
        assertThat(hours).hasSize(25);
        assertThat(hours.get(0).area90Km2()).isLessThan(1);
        assertThat(hours.get(6).area90Km2()).isGreaterThan(hours.get(0).area90Km2());
        assertThat(hours.get(24).area90Km2()).isGreaterThan(hours.get(6).area90Km2());
        for (Spread.Hour h : hours) {
            assertThat(h.area50Km2()).isLessThan(h.area90Km2());
            assertThat(h.ashoreShare()).isZero();
        }
    }

    @Test
    void eachZoneHoldsItsShareOfTheRuns() {
        Spread.Hour end = run(ALL_SEA, STEADY, 0, 100, 24).hours().getLast();
        assertThat(share(end.points(), end.zone90())).isBetween(0.82, 0.97);
        assertThat(share(end.points(), end.zone50())).isBetween(0.38, 0.62);
    }

    @Test
    void cloudSitsAroundTheCentralRoute() {
        Spread.Hour end = run(ALL_SEA, STEADY, 0, 100, 24).hours().getLast();
        DriftPoint central = new DriftModel(ALL_SEA).predict("life_raft", 0, 100, 0.9, STEADY, "test", 24).path().getLast();
        double lon = end.points().stream().mapToDouble(p -> p.get(0)).average().orElseThrow();
        double lat = end.points().stream().mapToDouble(p -> p.get(1)).average().orElseThrow();
        assertThat(ForecastField.km(lat, lon, central.lat(), central.lon())).isLessThan(5);
    }

    @Test
    void sameRequestGivesTheSameRuns() {
        assertThat(run(ALL_SEA, STEADY, 0, 100, 6)).isEqualTo(run(ALL_SEA, STEADY, 0, 100, 6));
    }

    @Test
    void runsStopAtTheShore() {
        LandMask eastIsLand = (lat, lon) -> lon > 100.05;
        Spread.Hour end = run(eastIsLand, ConditionsField.constant(new Conditions(0, 0, 1, 90)), 0, 100, 6).hours().getLast();
        assertThat(end.ashoreShare()).isGreaterThan(0.95);
        assertThat(end.points()).allSatisfy(p -> assertThat(p.get(0)).isLessThanOrEqualTo(100.0501));
    }

    @Test
    void threeDaysNearSingaporeTakeAFewSecondsAtMost() throws Exception {
        LandMask coast = new Coastline();
        long started = System.nanoTime();
        Spread spread = run(coast, STEADY, 1.22, 104.05, 72);
        double seconds = (System.nanoTime() - started) / 1e9;
        System.out.printf("72 h spread near Singapore: %.2f s, 90%% area %.1f km², ashore %.0f%%%n", seconds,
                spread.hours().getLast().area90Km2(), 100 * spread.hours().getLast().ashoreShare());
        assertThat(seconds).isLessThan(10);
    }

    /** Even-odd test, so holes count as outside. */
    private static double share(List<List<Double>> points, List<List<List<Double>>> rings) {
        long inside = points.stream().filter(p -> {
            boolean in = false;
            for (List<List<Double>> ring : rings) {
                for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
                    double xi = ring.get(i).get(0), yi = ring.get(i).get(1), xj = ring.get(j).get(0), yj = ring.get(j).get(1);
                    if ((yi > p.get(1)) != (yj > p.get(1)) && p.get(0) < (xj - xi) * (p.get(1) - yi) / (yj - yi) + xi) {
                        in = !in;
                    }
                }
            }
            return in;
        }).count();
        return (double) inside / points.size();
    }
}
