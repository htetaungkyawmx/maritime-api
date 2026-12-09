package com.mdt.maritime;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CloseUpApiTest extends ApiTest {

    private String detectionId() {
        String imageId = uploadedImageId();
        detectIn(imageId);
        return get("/detections?imageId=" + imageId).body().get("features").get(0).get("id").asString();
    }

    @Test
    void badSizeOrColourIsRefused() {
        String id = detectionId();
        assertThat(get("/detections/" + id + "/closeup?size=10").status()).isEqualTo(400);
        assertThat(get("/detections/" + id + "/closeup?color=red").status()).isEqualTo(400);
    }

    @Test
    void aPictureJavaCannotReadHasNoCloseUp() {
        // The test upload is not a real picture.
        assertThat(get("/detections/" + detectionId() + "/closeup").status()).isEqualTo(404);
    }
}
