package com.mdt.maritime.drift;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.mdt.maritime.common.Coastline;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.drift.DriftModel.Result;
import java.util.List;
import org.junit.jupiter.api.Test;

class DriftModelTest {

    private static final LandMask ALL_SEA = (lat, lon) -> false;

    private static Result predict(LandMask land, String label, double lat, double lon, Conditions c, int hours) {
        return new DriftModel(land).predict(label, lat, lon, 0.9, ConditionsField.constant(c), "test", hours);
    }

    private static DriftPoint end(String label, Conditions c, int hours) {
        return predict(ALL_SEA, label, 0, 100, c, hours).path().getLast();
    }

    @Test
    void eastwardCurrentMovesObjectEast() {
        DriftPoint end = end("person", new Conditions(0, 0, 1, 90), 1);
        assertThat(end.lon()).isCloseTo(100 + 3600 / 111_195.0, within(0.0001));
        assertThat(end.lat()).isCloseTo(0, within(0.0001));
    }

    @Test
    void windFromTheWestPushesObjectEast() {
        assertThat(end("life_raft", new Conditions(10, 270, 0, 0), 1).lon())
                .isCloseTo(100 + 0.035 * 10 * 3600 / 111_195.0, within(0.0001));
    }

    @Test
    void lifeRaftCatchesMoreWindThanPerson() {
        Conditions wind = new Conditions(10, 270, 0, 0);
        assertThat(end("life_raft", wind, 6).lon()).isGreaterThan(end("person", wind, 6).lon());
    }

    @Test
    void followsConditionsThatChangeEveryHour() {
        List<Conditions> eastThenNorth = List.of(new Conditions(0, 0, 1, 90), new Conditions(0, 0, 1, 0));
        Result r = new DriftModel(ALL_SEA).predict("person", 0, 100, 0.9, (lat, lon, h) -> eastThenNorth.get(h), "forecast", 2);
        double oneHour = 3600 / 111_195.0;
        assertThat(r.path().get(1).lon()).isCloseTo(100 + oneHour, within(0.0001));
        assertThat(r.path().get(1).lat()).isCloseTo(0, within(0.0001));
        assertThat(r.path().get(2).lat()).isCloseTo(oneHour, within(0.0001));
        assertThat(r.path().get(2).lon()).isCloseTo(100 + oneHour, within(0.0001));
        assertThat(r.explanation().summary()).contains("toward NE");
        assertThat(r.explanation().factors()).contains(new com.mdt.maritime.ai.Explanation.Factor("conditions", "forecast"));
        assertThat(r.explanation().factors().stream().filter(f -> f.name().equals("current")).findFirst().orElseThrow().value())
                .isEqualTo("1.00–1.00 m/s, mostly toward NE");
    }

    @Test
    void followsConditionsThatChangeFromPlaceToPlace() {
        ConditionsField eastThenNorth = (lat, lon, h) -> new Conditions(0, 0, 1, lon < 100.01 ? 90 : 0);
        Result r = new DriftModel(ALL_SEA).predict("person", 0, 100, 0.9, eastThenNorth, "forecast", 1);
        DriftPoint end = r.path().getLast();
        assertThat(end.lon()).isCloseTo(100.01, within(0.003));
        assertThat(end.lat()).isCloseTo((3600 - 1112) / 111_195.0, within(0.003));
        assertThat(r.used()).containsExactly(new Conditions(0, 0, 1, 90)); // where it was when the hour began
    }

    @Test
    void uncertaintyGrowsAndConfidenceFallsWithTime() {
        List<DriftPoint> path = predict(ALL_SEA, "container", 1, 103, new Conditions(8, 45, 0.4, 180), 48).path();
        for (int i = 1; i < path.size(); i++) {
            assertThat(path.get(i).radiusKm()).isGreaterThan(path.get(i - 1).radiusKm());
            assertThat(path.get(i).confidence()).isLessThan(path.get(i - 1).confidence());
        }
    }

    @Test
    void crossesTheDateLineWithoutBreaking() {
        DriftPoint end = predict(ALL_SEA, "person", 0, 179.99, new Conditions(0, 0, 1, 90), 1).path().getLast();
        assertThat(end.lon()).isNegative().isGreaterThanOrEqualTo(-180);
    }

    @Test
    void alwaysExplainsItself() {
        Result r = predict(ALL_SEA, "life_raft", 1, 103, new Conditions(8, 270, 0.4, 90), 24);
        assertThat(r.explanation().summary()).contains("toward E").contains("24 h");
        assertThat(r.explanation().factors().get(1).value()).isEqualTo("8.0 m/s from W");
        assertThat(predict(ALL_SEA, "x", 1, 103, new Conditions(0, 0, 0, 0), 24).explanation().summary())
                .contains("Almost no drift");
    }

    @Test
    void stopsAtTheCoast() {
        Result r = predict((lat, lon) -> lon > 100.1, "person", 0, 100, new Conditions(0, 0, 1, 90), 24);
        assertThat(r.ashoreHour()).isEqualTo(4); // 11.1 km at 3.6 km/h
        assertThat(r.path()).hasSize(25).allSatisfy(p -> assertThat(p.lon()).isLessThanOrEqualTo(100.1));
        assertThat(r.path().getLast().lon()).isCloseTo(100.1, within(0.003));
        assertThat(r.explanation().summary()).contains("reach shore within 4 h");
    }

    @Test
    void doesNotJumpOverASmallIslandEvenWhenFast() {
        LandMask island = (lat, lon) -> lon > 100.1 && lon < 100.105; // about 550 m wide
        Result r = predict(island, "person", 0, 100, new Conditions(0, 0, 10, 90), 6);
        assertThat(r.ashoreHour()).isEqualTo(1);
        assertThat(r.path().getLast().lon()).isLessThanOrEqualTo(100.1);
    }

    @Test
    void anInaccurateCoastlineDoesNotTrapAFloatingObject() {
        Result r = predict((lat, lon) -> lon < 100.005, "person", 0, 100, new Conditions(0, 0, 1, 90), 6); // "inland" by 550 m
        assertThat(r.ashoreHour()).isNull();
        assertThat(r.path().getLast().lon()).isGreaterThan(100.15);
    }

    @Test
    void objectsFarInlandStayPut() {
        Result r = predict((lat, lon) -> true, "person", 0, 100, new Conditions(8, 270, 1, 90), 6);
        assertThat(r.ashoreHour()).isZero();
        assertThat(r.path()).allSatisfy(p -> assertThat(p.lon()).isEqualTo(100));
    }

    /** The case that went wrong in the first demo: the raft was predicted to cross onto Bintan island. */
    @Test
    void raftInTheSingaporeStraitStopsAtTheRealCoast() throws Exception {
        Coastline coast = new Coastline();
        Result r = predict(coast, "life_raft", 1.2962, 104.0109, new Conditions(8, 315, 0.4, 90), 24);
        assertThat(r.ashoreHour()).isBetween(1, 23);
        assertThat(r.path()).noneMatch(p -> coast.isLand(p.lat(), p.lon()));
    }
}
