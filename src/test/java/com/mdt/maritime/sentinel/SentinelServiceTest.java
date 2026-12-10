package com.mdt.maritime.sentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.FileStorage;
import com.mdt.maritime.image.ImageResponse;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import com.mdt.maritime.image.Sensor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

class SentinelServiceTest {

    private static final String ID = "S1D_IW_GRDH_1SDV_20261206T165257_20261206T165322_005789_00B2A1_rtc";
    /** Skagen, Denmark: about 19 km × 19 km. */
    private static final BoundingBox SKAGEN = new BoundingBox(10.50, 57.64, 10.82, 57.81);
    private static final PlanetaryComputer.Scene SCENE = new PlanetaryComputer.Scene(ID, Instant.parse("2026-12-06T16:53:10Z"),
            "Sentinel-1D", "ascending", 117, List.of("VV", "VH"),
            List.of(List.of(new double[] {9.9, 56.2}, new double[] {14.6, 56.2}, new double[] {14.6, 58.2}, new double[] {9.9, 58.2})),
            new BoundingBox(9.9, 56.2, 14.6, 58.2));

    @TempDir
    Path dir;
    private final PlanetaryComputer pc = mock(PlanetaryComputer.class);
    private final SatelliteImageRepository images = mock(SatelliteImageRepository.class);
    private final FileStorage storage = mock(FileStorage.class);
    private final SentinelService service = new SentinelService(pc, images, storage);

    @BeforeEach
    void setUp() {
        when(pc.enabled()).thenReturn(true);
        when(images.findFirstByFilename(any())).thenReturn(Optional.empty());
        when(images.save(any())).thenAnswer(i -> i.getArgument(0));
        when(storage.newName("tif")).thenReturn("new.tif");
        when(storage.path("new.tif")).thenReturn(dir.resolve("new.tif"));
    }

    @Test
    void bringsInTheAreaAtTenMetresPerPixel() throws Exception {
        when(pc.scene(Mission.SENTINEL_1, ID)).thenReturn(SCENE);
        doAnswer(i -> Files.write(i.getArgument(5), new byte[1234])).when(pc)
                .download(eq(Mission.SENTINEL_1), eq(ID), eq(SKAGEN), anyInt(), anyInt(), any());

        ImageResponse image = service.importArea(ID, SKAGEN);

        verify(pc).download(Mission.SENTINEL_1, ID, SKAGEN, 1900, 1890, dir.resolve("new.tif"));
        assertThat(image.sensor()).isEqualTo(Sensor.SAR);
        assertThat(image.capturedAt()).isEqualTo(Instant.parse("2026-12-06T16:53:10Z"));
        assertThat(image.provider()).startsWith("Sentinel-1D (Copernicus, ESA) via Microsoft Planetary Computer: ascending orbit 117");
        assertThat(image.filename()).isEqualTo(ID + "_vv_10.5000_57.6400_10.8200_57.8100.tif");
        assertThat(image.bbox()).containsExactly(10.50, 57.64, 10.82, 57.81);
        assertThat(image.sizeBytes()).isEqualTo(1234);
    }

    @Test
    void bringsInOpticalAndThermalPicturesAtTheirOwnPixelSize() throws Exception {
        PlanetaryComputer.Scene optical = new PlanetaryComputer.Scene("S2B_MSIL2A_20261205T032119_R118_T48NUG_20261205T070549",
                Instant.parse("2026-12-05T03:21:19Z"), "Sentinel-2B", null, null, List.of(), SCENE.footprint(), SCENE.bounds(), 42.4);
        PlanetaryComputer.Scene thermal = new PlanetaryComputer.Scene("LC09_L2SP_125059_20261130_02_T1",
                Instant.parse("2026-11-30T03:16:00Z"), "Landsat 9", null, null, List.of(), SCENE.footprint(), SCENE.bounds(), 69.6);
        when(pc.scene(Mission.SENTINEL_2, optical.id())).thenReturn(optical);
        when(pc.scene(Mission.LANDSAT, thermal.id())).thenReturn(thermal);
        doAnswer(i -> Files.write(i.getArgument(5), new byte[10])).when(pc).download(any(), any(), any(), anyInt(), anyInt(), any());

        ImageResponse eo = service.importArea(Mission.SENTINEL_2, optical.id(), SKAGEN);
        ImageResponse ir = service.importArea(Mission.LANDSAT, thermal.id(), SKAGEN);

        verify(pc).download(Mission.SENTINEL_2, optical.id(), SKAGEN, 1900, 1890, dir.resolve("new.tif"));
        verify(pc).download(Mission.LANDSAT, thermal.id(), SKAGEN, 633, 630, dir.resolve("new.tif"));
        assertThat(eo.sensor()).isEqualTo(Sensor.EO);
        assertThat(eo.filename()).isEqualTo(optical.id() + "_visual_10.5000_57.6400_10.8200_57.8100.tif");
        assertThat(eo.provider()).contains("true colour").contains("42% cloud");
        assertThat(ir.sensor()).isEqualTo(Sensor.THERMAL);
        assertThat(ir.provider()).startsWith("Landsat 9 (USGS, NASA)").contains("surface temperature");
    }

    @Test
    void doesNotBringTheSameAreaInTwice() {
        SatelliteImage existing = SatelliteImage.builder().id(UUID.randomUUID()).build();
        when(images.findFirstByFilename(SentinelService.filename(ID, SKAGEN))).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.importArea(ID, SKAGEN)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("already in the dashboard");
        verify(pc, never()).download(any(), any(), any(), anyInt(), anyInt(), any());
    }

    @Test
    void refusesAreasTooBigOrOutsideThePicture() {
        assertThatThrownBy(() -> service.importArea(ID, new BoundingBox(10.0, 57.0, 11.0, 58.0)))
                .hasMessageContaining("at most 20 km across");
        when(pc.scene(Mission.SENTINEL_1, ID)).thenReturn(SCENE);
        assertThatThrownBy(() -> service.importArea(ID, new BoundingBox(8.0, 57.65, 8.3, 57.8)))
                .hasMessageContaining("covers only 0%");
    }

    @Test
    void offersPicturesThatCoverTheAreaAndSaysWhichAreIn() {
        when(pc.search(eq(Mission.SENTINEL_1), eq(SKAGEN), any(), any())).thenReturn(List.of(SCENE));
        UUID imported = UUID.randomUUID();
        when(images.findFirstByFilename(SentinelService.filename(ID, SKAGEN)))
                .thenReturn(Optional.of(SatelliteImage.builder().id(imported).build()));

        assertThat(service.search(SKAGEN, 14)).singleElement().satisfies(s -> {
            assertThat(s.coverPct()).isEqualTo(100);
            assertThat(s.importedImageId()).isEqualTo(imported);
            assertThat(s.credit()).startsWith("Contains modified Copernicus Sentinel data 2026");
        });
    }

    @Test
    void saysWhenTurnedOff() {
        when(pc.enabled()).thenReturn(false);
        assertThatThrownBy(() -> service.search(SKAGEN, 14)).hasMessageContaining("turned off");
    }
}
