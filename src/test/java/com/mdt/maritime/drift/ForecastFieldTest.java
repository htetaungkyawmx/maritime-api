package com.mdt.maritime.drift;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.mdt.maritime.drift.WeatherSource.Forecast;
import com.mdt.maritime.drift.WeatherSource.Place;
import com.mdt.maritime.drift.WeatherSource.Series;
import java.util.List;
import org.junit.jupiter.api.Test;

class ForecastFieldTest {

    /** The same motion for each of {@code hours} hours. */
    private static Series steady(double lat, double lon, double east, double north) {
        return new Series(new Place(lat, lon), new double[] {east, east}, new double[] {north, north});
    }

    private static final Series STILL_AIR = steady(0, 0, 0, 0);

    @Test
    void atACellItIsThatCell() {
        ForecastField f = new ForecastField(new Forecast(List.of(steady(0, 100, 0, -5)),
                List.of(steady(0, 100, 1, 0), steady(0, 100.1, 0, 1)), "x"));
        Conditions c = f.at(0, 100, 0);
        assertThat(c.windSpeedMps()).isEqualTo(5);
        assertThat(c.windFromDeg()).isEqualTo(0); // blowing south, so it comes from the north
        assertThat(c.currentSpeedMps()).isEqualTo(1);
        assertThat(c.currentTowardDeg()).isEqualTo(90);
    }

    @Test
    void halfwayIsTheAverage() {
        ForecastField f = new ForecastField(new Forecast(List.of(STILL_AIR),
                List.of(steady(0, 100, 1, 0), steady(0, 100.1, 0, 1)), "x"));
        Conditions c = f.at(0, 100.05, 0);
        assertThat(c.currentTowardDeg()).isEqualTo(45);
        assertThat(c.currentSpeedMps()).isCloseTo(Math.sqrt(0.5), within(0.001));
    }

    @Test
    void nearerCellsCountMore() {
        ForecastField f = new ForecastField(new Forecast(List.of(STILL_AIR),
                List.of(steady(0, 100, 1, 0), steady(0, 100.1, 0, 1)), "x"));
        assertThat(f.at(0, 100.02, 0).currentTowardDeg()).isGreaterThan(80);
    }

    @Test
    void usesTheHourAsked() {
        Series turning = new Series(new Place(0, 100), new double[] {1, 0}, new double[] {0, 1});
        ForecastField f = new ForecastField(new Forecast(List.of(STILL_AIR), List.of(turning), "x"));
        assertThat(f.at(0, 100, 0).currentTowardDeg()).isEqualTo(90);
        assertThat(f.at(0, 100, 1).currentTowardDeg()).isEqualTo(0);
        assertThat(f.at(0, 100, 5).currentTowardDeg()).isEqualTo(0); // past the end: the last hour
    }

    @Test
    void theSameCellIsKeptOnce() {
        Forecast f = new Forecast(List.of(STILL_AIR), List.of(steady(0, 100, 1, 0)), "x")
                .plus(new Forecast(List.of(STILL_AIR), List.of(steady(0, 100, 1, 0), steady(1, 100, 1, 0)), "x"));
        assertThat(f.wind()).hasSize(1);
        assertThat(f.current()).hasSize(2);
    }
}
