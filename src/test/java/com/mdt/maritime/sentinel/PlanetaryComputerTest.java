package com.mdt.maritime.sentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.config.MaritimeProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

class PlanetaryComputerTest {

    private static final String STAC = "https://stac.test/api/stac/v1";
    private static final String DATA = "https://data.test/api/data/v1";
    private static final String ID = "S1D_IW_GRDH_1SDV_20261208T112443_20261208T112508_005812_00B31E_rtc";
    /** The swath runs north-north-west; its east edge crosses 104.1 E. */
    private static final String ITEM = """
            {"type":"Feature","id":"%s","bbox":[103.5,0.9,104.3,1.6],
             "geometry":{"type":"Polygon","coordinates":[[[103.5,0.9],[104.0,0.9],[104.2,1.6],[103.7,1.6],[103.5,0.9]]]},
             "properties":{"datetime":"2026-12-08T11:24:56.408476Z","platform":"sentinel-1d","sat:orbit_state":"ascending",
                           "sat:relative_orbit":171,"sar:polarizations":["VV","VH"]}}
            """.formatted(ID);

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final PlanetaryComputer pc = new PlanetaryComputer(builder.build(),
            new MaritimeProperties.Sentinel(true, STAC, DATA, "sentinel-1-rtc"));

    @Test
    void searchesTheCatalogueAndReadsEachPicture() {
        server.expect(requestTo(STAC + "/search")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("\"collections\":[\"sentinel-1-rtc\"]"),
                        org.hamcrest.Matchers.containsString("\"bbox\":[103.9,1.2,104.1,1.3]"),
                        org.hamcrest.Matchers.containsString("2026-11-24T00:00:00Z/2026-12-09T00:00:00Z"))))
                .andRespond(withSuccess("{\"type\":\"FeatureCollection\",\"features\":[" + ITEM + ",{\"id\":\"broken\"}]}",
                        MediaType.APPLICATION_JSON));

        List<PlanetaryComputer.Scene> scenes = pc.search(new BoundingBox(103.9, 1.2, 104.1, 1.3),
                Instant.parse("2026-11-24T00:00:00Z"), Instant.parse("2026-12-09T00:00:00Z"));

        assertThat(scenes).singleElement().satisfies(s -> {
            assertThat(s.id()).isEqualTo(ID);
            assertThat(s.capturedAt()).isEqualTo(Instant.parse("2026-12-08T11:24:56.408476Z"));
            assertThat(s.platform()).isEqualTo("Sentinel-1D");
            assertThat(s.orbit()).isEqualTo("ascending");
            assertThat(s.relativeOrbit()).isEqualTo(171);
            assertThat(s.polarisations()).containsExactly("VV", "VH");
        });
        server.verify();
    }

    @Test
    void measuresHowMuchOfAnAreaThePictureCovers() {
        server.expect(requestTo(STAC + "/collections/sentinel-1-rtc/items/" + ID)).andRespond(withSuccess(ITEM, MediaType.APPLICATION_JSON));
        PlanetaryComputer.Scene scene = pc.scene(ID);

        assertThat(scene.covers(new BoundingBox(103.7, 1.1, 103.8, 1.2))).isEqualTo(1.0);
        assertThat(scene.covers(new BoundingBox(104.4, 1.1, 104.5, 1.2))).isZero();
        // the swath's slanted east edge runs through this area
        assertThat(scene.covers(new BoundingBox(104.0, 1.2, 104.2, 1.3))).isBetween(0.3, 0.7);
    }

    @Test
    void downloadsOnlyTheAreaAsAGeoTiff(@TempDir Path dir) throws Exception {
        server.expect(requestTo(DATA + "/item/bbox/104.000000,1.180000,104.150000,1.300000/1670x1335.tif"
                        + "?collection=sentinel-1-rtc&item=" + ID + "&assets=vv&return_mask=false"))
                .andRespond(withSuccess(new byte[] {'I', 'I', 42, 0}, MediaType.parseMediaType("image/tiff")));
        Path file = dir.resolve("crop.tif");

        pc.download(ID, new BoundingBox(104.0, 1.18, 104.15, 1.30), 1670, 1335, file);

        assertThat(Files.readAllBytes(file)).containsExactly('I', 'I', 42, 0);
    }

    @Test
    void refusesNamesThatAreNotPictureNamesAndExplainsUpstreamFailures() {
        assertThatThrownBy(() -> pc.scene("../../secrets")).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Not a Sentinel-1 picture name");
        server.expect(requestTo(STAC + "/collections/sentinel-1-rtc/items/" + ID)).andRespond(withResourceNotFound());
        assertThatThrownBy(() -> pc.scene(ID)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("HTTP 404");
    }
}
