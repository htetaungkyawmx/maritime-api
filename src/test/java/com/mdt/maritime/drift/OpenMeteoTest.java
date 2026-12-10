package com.mdt.maritime.drift;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.drift.WeatherSource.Forecast;
import com.mdt.maritime.drift.WeatherSource.Place;
import com.mdt.maritime.drift.WeatherSource.Series;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class OpenMeteoTest {

    private static final String FORECAST = "https://forecast.test/v1/forecast";
    private static final String MARINE = "https://marine.test/v1/marine";
    private static final String HISTORICAL = "https://historical.test/v1/forecast";
    /** 2026-12-09 03:00 UTC */
    private static final long T0 = 1796785200L;
    private static final List<Place> TWO_PLACES = List.of(new Place(1.29621, 104.01089), new Place(1.2, 103.95));

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private OpenMeteo openMeteo(boolean enabled, String key) {
        return new OpenMeteo(builder.build(), new MaritimeProperties.Weather(enabled, FORECAST, HISTORICAL, MARINE, key));
    }

    private static String wind(double lat, double lon, String times, String speeds) {
        return """
                {"latitude":%s,"longitude":%s,
                 "hourly_units":{"time":"unixtime","wind_speed_10m":"m/s","wind_direction_10m":"°"},
                 "hourly":{"time":%s,"wind_speed_10m":%s,"wind_direction_10m":[270,0]}}
                """.formatted(lat, lon, times, speeds);
    }

    private static String current(double lat, double lon) {
        return """
                {"latitude":%s,"longitude":%s,
                 "hourly_units":{"time":"unixtime","ocean_current_velocity":"km/h","ocean_current_direction":"°"},
                 "hourly":{"time":[%d,%d],"ocean_current_velocity":[3.6,7.2],"ocean_current_direction":[90,180]}}
                """.formatted(lat, lon, T0, T0 + 3600);
    }

    private static final String BOTH_HOURS = "[%d,%d]".formatted(T0, T0 + 3600);

    @Test
    void asksForEveryPlaceAtOnceAndConvertsUnits() {
        server.expect(requestTo(startsWith(FORECAST)))
                .andExpect(queryParam("latitude", "1.2962,1.2000"))
                .andExpect(queryParam("longitude", "104.0109,103.9500"))
                .andExpect(queryParam("hourly", "wind_speed_10m,wind_direction_10m"))
                .andExpect(queryParam("cell_selection", "sea"))
                .andExpect(queryParam("start_hour", "2026-12-09T03:00"))
                .andExpect(queryParam("end_hour", "2026-12-09T04:00"))
                .andExpect(queryParam("apikey", "secret"))
                .andRespond(withSuccess("[" + wind(1.30, 104.0, BOTH_HOURS, "[5.0,6.0]") + ","
                        + wind(1.23, 103.92, BOTH_HOURS, "[1.0,2.0]") + "]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE)))
                .andExpect(queryParam("hourly", "ocean_current_velocity,ocean_current_direction"))
                .andRespond(withSuccess("[" + current(1.29, 104.04) + "," + current(1.21, 103.96) + "]", MediaType.APPLICATION_JSON));

        // Seen at 03:35: the forecast hour it falls in is 03:00.
        Forecast f = openMeteo(true, "secret").hourly(TWO_PLACES, Instant.parse("2026-12-09T03:35:00Z"), 2);

        server.verify();
        assertThat(f.source()).contains("Open-Meteo.com").contains("CC BY 4.0");
        assertThat(f.wind()).extracting(Series::cell).containsExactly(new Place(1.30, 104.0), new Place(1.23, 103.92));
        Series wind = f.wind().getFirst();
        assertThat(wind.east()[0]).isCloseTo(5.0, within(1e-9)); // from the west, so moving east
        assertThat(wind.north()[1]).isCloseTo(-6.0, within(1e-9)); // from the north, so moving south
        Series sea = f.current().get(1);
        assertThat(sea.east()[0]).isCloseTo(1.0, within(1e-9)); // 3.6 km/h toward the east
        assertThat(sea.north()[1]).isCloseTo(-2.0, within(1e-9)); // 7.2 km/h toward the south
    }

    @Test
    void hoursOlderThanTheForecastKeepsComeFromItsArchive() {
        server.expect(requestTo(startsWith(FORECAST))).andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON)
                .body("{\"reason\":\"Parameter 'start_hour' is out of allowed range from 2026-09-08 to 2026-12-25\",\"error\":true}"));
        server.expect(requestTo(startsWith(HISTORICAL)))
                .andExpect(queryParam("start_hour", "2026-12-09T03:00"))
                .andRespond(withSuccess(wind(1, 104, BOTH_HOURS, "[5.0,6.0]"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE))).andRespond(withSuccess(current(1, 104), MediaType.APPLICATION_JSON));
        Forecast f = openMeteo(true, "").hourly(List.of(new Place(1, 104)), Instant.ofEpochSecond(T0), 2);
        server.verify();
        assertThat(f.wind().getFirst().east()[0]).isCloseTo(5.0, within(1e-9));
    }

    @Test
    void oneDeliveredPlaceComesBackAsAnObjectAndNeedsNoKey() {
        server.expect(requestTo(not(containsString("apikey"))))
                .andRespond(withSuccess(wind(1, 104, BOTH_HOURS, "[5.0,6.0]"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE))).andRespond(withSuccess(current(1, 104), MediaType.APPLICATION_JSON));
        Forecast f = openMeteo(true, "").hourly(List.of(new Place(1, 104)), Instant.ofEpochSecond(T0), 2);
        server.verify();
        assertThat(f.wind()).hasSize(1);
        assertThat(f.current()).hasSize(1);
    }

    @Test
    void placesWithMissingHoursAreLeftOutNotGuessed() {
        server.expect(requestTo(startsWith(FORECAST))).andRespond(withSuccess("["
                + wind(1.30, 104.0, BOTH_HOURS, "[5.0,null]") + ","
                + wind(1.23, 103.92, BOTH_HOURS, "[1.0,2.0]") + "]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE)))
                .andRespond(withSuccess("[" + current(1.29, 104.04) + "," + current(1.21, 103.96) + "]", MediaType.APPLICATION_JSON));
        Forecast f = openMeteo(true, null).hourly(TWO_PLACES, Instant.ofEpochSecond(T0), 2);
        assertThat(f.wind()).extracting(Series::cell).containsExactly(new Place(1.23, 103.92));
    }

    @Test
    void noUsablePlaceIsReported() {
        server.expect(requestTo(startsWith(FORECAST)))
                .andRespond(withSuccess(wind(1, 104, "[%d,%d]".formatted(T0 + 3600, T0 + 7200), "[5.0,6.0]"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE))).andRespond(withSuccess(current(1, 104), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> openMeteo(true, null).hourly(List.of(new Place(1, 104)), Instant.ofEpochSecond(T0), 2))
                .isInstanceOf(WeatherSource.Unavailable.class)
                .hasMessage("No wind data from 2026-12-09T03:00 UTC for 2 h here");
    }

    @Test
    void passesOnTheServicesReason() {
        server.expect(requestTo(startsWith(FORECAST))).andRespond(withBadRequest()
                .body("{\"reason\":\"The supplied API key is invalid.\",\"error\":true}")
                .contentType(MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> openMeteo(true, null).hourly(TWO_PLACES, Instant.ofEpochSecond(T0), 2))
                .isInstanceOf(WeatherSource.Unavailable.class)
                .hasMessage("The weather service refused: The supplied API key is invalid.");
    }

    @Test
    void sendsNothingWhenTurnedOff() {
        assertThatThrownBy(() -> openMeteo(false, null).hourly(TWO_PLACES, Instant.ofEpochSecond(T0), 2))
                .isInstanceOf(WeatherSource.Unavailable.class).hasMessageContaining("turned off");
        server.verify(); // no request was made
    }

    private static final String AIR = """
            {"latitude":1.23,"longitude":104.06,
             "hourly_units":{"time":"unixtime","wind_speed_10m":"km/h","wind_direction_10m":"°","wind_gusts_10m":"km/h",
                             "temperature_2m":"°C","visibility":"m"},
             "hourly":{"time":[%d],"wind_speed_10m":[36],"wind_direction_10m":[225],"wind_gusts_10m":[54],
                       "temperature_2m":[28.7],"visibility":[5100]}}
            """.formatted(T0);

    @Test
    void seaStateReadsBothServicesForOneHour() {
        server.expect(requestTo(startsWith(FORECAST))).andExpect(queryParam("start_hour", "2026-12-09T03:00"))
                .andExpect(queryParam("end_hour", "2026-12-09T03:00"))
                .andRespond(withSuccess(AIR, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE))).andRespond(withSuccess("""
                {"latitude":1.29,"longitude":104.04,
                 "hourly_units":{"time":"unixtime","wave_height":"m","wave_direction":"°","wave_period":"s",
                                 "ocean_current_velocity":"km/h","ocean_current_direction":"°","sea_surface_temperature":"°C"},
                 "hourly":{"time":[%d],"wave_height":[0.8],"wave_direction":[57],"wave_period":[5.85],
                           "ocean_current_velocity":[1.8],"ocean_current_direction":[241],"sea_surface_temperature":[30.7]}}
                """.formatted(T0), MediaType.APPLICATION_JSON));

        WeatherSource.SeaState sea = openMeteo(true, null).seaState(new Place(1.2636, 104.0445), Instant.ofEpochSecond(T0 + 1500));

        assertThat(sea.hour()).isEqualTo(Instant.ofEpochSecond(T0));
        assertThat(sea.windSpeedMps()).isEqualTo(10.0);
        assertThat(sea.windGustMps()).isEqualTo(15.0);
        assertThat(sea.windFromDeg()).isEqualTo(225.0);
        assertThat(sea.airTempC()).isEqualTo(28.7);
        assertThat(sea.visibilityM()).isEqualTo(5100.0);
        assertThat(sea.waveHeightM()).isEqualTo(0.8);
        assertThat(sea.wavePeriodS()).isEqualTo(5.85);
        assertThat(sea.waveFromDeg()).isEqualTo(57.0);
        assertThat(sea.currentSpeedMps()).isEqualTo(0.5);
        assertThat(sea.currentTowardDeg()).isEqualTo(241.0);
        assertThat(sea.waterTempC()).isEqualTo(30.7);
        assertThat(sea.source()).contains("Open-Meteo.com");
        server.verify();
    }

    @Test
    void missingSeaValuesAreLeftEmpty() {
        server.expect(requestTo(startsWith(FORECAST))).andRespond(withSuccess(AIR.replace("\"visibility\":\"m\"", "\"visibility\":\"ft\""),
                MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE))).andRespond(withSuccess("""
                {"hourly_units":{"time":"unixtime","wave_height":"m"},"hourly":{"time":[%d],"wave_height":[null]}}
                """.formatted(T0), MediaType.APPLICATION_JSON));

        WeatherSource.SeaState sea = openMeteo(true, null).seaState(new Place(1.2636, 104.0445), Instant.ofEpochSecond(T0));

        assertThat(sea.windSpeedMps()).isEqualTo(10.0);
        assertThat(sea.visibilityM()).as("unknown unit").isNull();
        assertThat(sea.waveHeightM()).isNull();
        assertThat(sea.waterTempC()).isNull();
    }

    @Test
    void noSeaDataAtAllIsUnavailable() {
        String empty = "{\"hourly_units\":{},\"hourly\":{\"time\":[]}}";
        server.expect(requestTo(startsWith(FORECAST))).andRespond(withSuccess(empty, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(MARINE))).andRespond(withSuccess(empty, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> openMeteo(true, null).seaState(new Place(1, 104), Instant.ofEpochSecond(T0)))
                .isInstanceOf(WeatherSource.Unavailable.class).hasMessageContaining("No sea data");
    }

    @Test
    void seaStateLookUpCanBeTurnedOff() {
        assertThatThrownBy(() -> openMeteo(false, null).seaState(new Place(1, 104), Instant.ofEpochSecond(T0)))
                .isInstanceOf(WeatherSource.Unavailable.class).hasMessageContaining("turned off");
        server.verify();
    }
}
