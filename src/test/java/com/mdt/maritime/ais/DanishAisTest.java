package com.mdt.maritime.ais;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class DanishAisTest {

    private static final UUID SKAGEN = UUID.randomUUID();
    private static final UUID SINGAPORE = UUID.randomUUID();

    private final SatelliteImageRepository images = mock(SatelliteImageRepository.class);
    private final AisService ais = mock(AisService.class);
    private final List<String> opened = new ArrayList<>();
    private final List<AisReport> kept = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private final List<Duration> every = new ArrayList<>();
    private static final BoundingBox SKAGEN_ROADS = new BoundingBox(10.40, 57.55, 10.95, 57.85);

    private DanishAis danish(boolean enabled) throws Exception {
        when(images.findById(SKAGEN)).thenReturn(Optional.of(image(10.45, 57.62, 10.85, 57.82)));
        when(images.findById(SINGAPORE)).thenReturn(Optional.of(image(104.0, 1.18, 104.15, 1.30)));
        when(ais.load(any(), any(), any(AisCsv.Window.class), eq("operator"))).thenAnswer(i -> {
            AisCsv.read(i.getArgument(1), i.getArgument(2), kept::add);
            return null;
        });
        when(ais.load(any(), any(), any(AisCsv.Window.class), any(Duration.class), eq("operator"))).thenAnswer(i -> {
            names.add(i.getArgument(0));
            every.add(i.getArgument(3));
            AisCsv.read(i.getArgument(1), i.getArgument(2), kept::add);
            return null;
        });
        return new DanishAis(new MaritimeProperties.DanishAis(enabled, "https://ais.test"), images, ais, file -> {
            opened.add(file);
            return zipped("""
                    # Timestamp,Type of mobile,MMSI,Latitude,Longitude,Navigational status,ROT,SOG,COG,Heading,IMO,Callsign,Name,Ship type
                    06/12/2026 16:50:00,Class A,219000001,57.70,10.60,Under way using engine,0,12.1,45.0,44,Unknown,OXAB,NEAR,Cargo
                    06/12/2026 16:50:00,Class A,219000002,55.60,12.70,Under way using engine,0,12.1,45.0,44,Unknown,OXAC,COPENHAGEN,Cargo
                    06/12/2026 12:00:00,Class A,219000003,57.70,10.60,Moored,0,0,0,0,Unknown,OXAD,EARLIER,Tug
                    """);
        });
    }

    private static SatelliteImage image(double minLon, double minLat, double maxLon, double maxLat) {
        return SatelliteImage.builder().capturedAt(Instant.parse("2026-12-06T16:53:10Z"))
                .minLon(minLon).minLat(minLat).maxLon(maxLon).maxLat(maxLat).build();
    }

    private static ByteArrayInputStream zipped(String csv) throws java.io.IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("aisdk-2026-12-06.csv"));
            zip.write(csv.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }

    @Test
    void keepsOnlyShipsNearThePictureWithinAnHour() throws Exception {
        danish(true).loadFor(SKAGEN, "operator");

        assertThat(opened).containsExactly("aisdk-2026-12-06.zip");
        assertThat(kept).extracting(AisReport::name).containsExactly("NEAR");
    }

    @Test
    void readsBothDaysWhenThePictureIsNearMidnight() {
        assertThat(DanishAis.files(Instant.parse("2026-12-06T23:30:00Z"))).containsExactly("aisdk-2026-12-06.zip", "aisdk-2026-12-07.zip");
        assertThat(DanishAis.files(Instant.parse("2026-12-06T05:40:00Z"))).containsExactly("aisdk-2026-12-06.zip");
    }

    @Test
    void refusesPicturesOutsideDanishWatersWithoutDownloading() throws Exception {
        DanishAis danish = danish(true);
        assertThatThrownBy(() -> danish.loadFor(SINGAPORE, "operator")).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Danish waters only");
        assertThat(opened).isEmpty();
    }

    @Test
    void aWholeDayInOneAreaKeepsEveryHourButOnlyThatArea() throws Exception {
        danish(true).loadDay(LocalDate.parse("2026-12-06"), SKAGEN_ROADS, "operator");

        assertThat(opened).containsExactly("aisdk-2026-12-06.zip");
        assertThat(kept).extracting(AisReport::name).containsExactly("NEAR", "EARLIER");
        assertThat(every).containsExactly(Duration.ofMinutes(1));
        assertThat(names.getFirst()).startsWith("Danish Maritime Authority aisdk-2026-12-06.zip, 57.55–57.85°N 10.40–10.95°E");
    }

    @Test
    void aDayIsRefusedOutsideDanishWatersTooLargeOrNotYetPublishedWithoutDownloading() throws Exception {
        DanishAis danish = danish(true);
        LocalDate day = LocalDate.parse("2026-12-06");
        assertThatThrownBy(() -> danish.loadDay(day, new BoundingBox(103.6, 1.1, 104.0, 1.4), "operator"))
                .hasMessageContaining("Danish waters only");
        assertThatThrownBy(() -> danish.loadDay(day, new BoundingBox(10.0, 57.0, 12.0, 58.0), "operator"))
                .hasMessageContaining("at most 100 km across");
        assertThatThrownBy(() -> danish.loadDay(LocalDate.now(java.time.ZoneOffset.UTC), SKAGEN_ROADS, "operator"))
                .hasMessageContaining("before today");
        assertThat(opened).isEmpty();
    }

    @Test
    void saysWhenTurnedOff() throws Exception {
        DanishAis danish = danish(false);
        assertThatThrownBy(() -> danish.loadFor(SKAGEN, "operator")).hasMessageContaining("turned off");
    }
}
