package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.mdt.maritime.drift.WeatherSource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

class AutoDriftTest extends ApiTest {

    @MockitoBean
    WeatherSource weather;

    private String raftId() {
        String imageId = uploadedImageId();
        detectIn(imageId);
        return get("/detections?label=life_raft&imageId=" + imageId).body().get("features").get(0).get("id").asString();
    }

    @Test
    void looksUpWindAndCurrentWhenNoneAreGiven() {
        String raft = raftId();
        when(weather.hourly(anyList(), eq(Instant.parse("2026-12-01T00:00:00Z")), eq(6))).thenAnswer(call -> {
            List<WeatherSource.Place> places = call.getArgument(0);
            List<WeatherSource.Series> still = places.stream()
                    .map(p -> new WeatherSource.Series(p, new double[6], new double[6])).toList();
            return new WeatherSource.Forecast(still, still, "Test forecast");
        });

        Res res = post("/detections/" + raft + "/drift", Map.of("hours", 6));

        assertThat(res.status()).as("%s", res.body()).isEqualTo(201);
        assertThat(res.body().get("conditionsSource").asString()).isEqualTo("Hourly forecast where it was seen, from Test forecast");
        assertThat(res.body().get("path").size()).isEqualTo(7);
        JsonNode first = res.body().get("explanation").get("factors").get(0);
        assertThat(first.get("value").asString()).endsWith("Test forecast");
        assertThat(get("/detections/" + raft + "/drift").body().get(0).get("conditionsSource").asString()).endsWith("Test forecast");
    }

    @Test
    void enteredValuesAreUsedWithoutAskingTheService() {
        Res res = post("/detections/" + raftId() + "/drift", Map.of("hours", 6, "windSpeedMps", 8, "windFromDeg", 315,
                "currentSpeedMps", 0.4, "currentTowardDeg", 90));
        assertThat(res.body().get("conditionsSource").asString()).isEqualTo("Entered by the operator; held constant");
        verifyNoInteractions(weather);

        JsonNode spread = res.body().get("spread");
        assertThat(spread.get("runs").asInt()).isEqualTo(500);
        assertThat(spread.get("hours").size()).isEqualTo(7);
        JsonNode last = spread.get("hours").get(6);
        assertThat(last.get("area90Km2").asDouble()).isGreaterThan(last.get("area50Km2").asDouble());
        assertThat(last.get("zone90").size()).isPositive();
        assertThat(last.get("points").size()).isEqualTo(150);
        assertThat(res.body().get("explanation").get("factors").toString()).contains("500 runs");
    }

    @Test
    void partlyEnteredValuesAreRefused() {
        Res res = post("/detections/" + raftId() + "/drift", Map.of("hours", 6, "windSpeedMps", 8));
        assertThat(res.status()).isEqualTo(400);
        assertThat(res.body().get("detail").asString()).contains("all four");
    }

    @Test
    void anUnavailableServiceTellsTheOperatorWhatToDo() {
        String raft = raftId();
        when(weather.hourly(anyList(), any(), eq(6))).thenThrow(new WeatherSource.Unavailable("The weather service did not answer"));
        Res res = post("/detections/" + raft + "/drift", Map.of("hours", 6));
        assertThat(res.status()).isEqualTo(503);
        assertThat(res.body().get("detail").asString())
                .isEqualTo("The weather service did not answer. Enter wind and current by hand instead.");
    }
}
