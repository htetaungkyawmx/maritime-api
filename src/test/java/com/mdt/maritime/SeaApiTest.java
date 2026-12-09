package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mdt.maritime.drift.WeatherSource;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class SeaApiTest extends ApiTest {

    @MockitoBean
    WeatherSource weather;

    private String detectionId() {
        String imageId = uploadedImageId();
        detectIn(imageId);
        return get("/detections?imageId=" + imageId).body().get("features").get(0).get("id").asString();
    }

    @Test
    void givesTheSeaWhereAndWhenTheObjectWasSeenAndRemembersIt() {
        String id = detectionId();
        when(weather.seaState(any(), any())).thenReturn(new WeatherSource.SeaState(Instant.parse("2026-12-01T00:00:00Z"),
                6.2, 9.0, 225.0, 28.5, 10_000.0, 0.8, 5.5, 220.0, 0.3, 90.0, 29.5, "Test sea"));

        Res res = get("/detections/" + id + "/sea");
        assertThat(res.status()).as("%s", res.body()).isEqualTo(200);
        assertThat(res.body().get("waveHeightM").asDouble()).isEqualTo(0.8);
        assertThat(res.body().get("waterTempC").asDouble()).isEqualTo(29.5);
        assertThat(res.body().get("source").asString()).isEqualTo("Test sea");

        get("/detections/" + id + "/sea");
        verify(weather, times(1)).seaState(any(), any());
    }

    @Test
    void aBadTimeIsRefused() {
        assertThat(get("/detections/" + detectionId() + "/sea?at=yesterday").status()).isEqualTo(400);
    }

    @Test
    void anUnavailableServiceSaysWhy() {
        String id = detectionId();
        when(weather.seaState(any(), any())).thenThrow(new WeatherSource.Unavailable("The weather service did not answer"));
        Res res = get("/detections/" + id + "/sea?at=now");
        assertThat(res.status()).isEqualTo(503);
        assertThat(res.body().get("detail").asString()).contains("did not answer");
    }
}
