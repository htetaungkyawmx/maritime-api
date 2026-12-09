package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.mdt.maritime.ai.AiEngine;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

class JobFailureTest extends ApiTest {

    @MockitoBean
    AiEngine ai;

    @Test
    void aiFailureIsReportedOnTheJob() {
        when(ai.detect(any())).thenThrow(new IllegalStateException("AI service is down"));
        JsonNode job = waitForJob(post("/jobs", Map.of("imageId", uploadedImageId())));
        assertThat(job.get("status").asString()).isEqualTo("FAILED");
        assertThat(job.get("error").asString()).isEqualTo("AI service is down");
        assertThat(get("/detections").body().get("features").size()).isZero();
    }
}
