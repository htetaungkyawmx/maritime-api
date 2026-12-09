package com.mdt.maritime.ais;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.mdt.maritime.ai.DemoScene;
import com.mdt.maritime.ais.AisMatcher.Cover;
import com.mdt.maritime.ais.AisMatcher.Hazard;
import com.mdt.maritime.ais.AisMatcher.Picture;
import com.mdt.maritime.ais.AisMatcher.Seen;
import com.mdt.maritime.ais.AisMatcher.Verdict;
import com.mdt.maritime.ais.AisMatcher.Vessel;
import com.mdt.maritime.ais.AisMatcher.VesselCheck;
import com.mdt.maritime.common.Coastline;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AisMatcherTest {

    private static final Instant T = Instant.parse("2026-12-09T02:30:00Z");
    private static final Picture PICTURE = new Picture(UUID.randomUUID(), T, 104.0, 1.2, 104.1, 1.3, true);
    private static final List<Cover> COVER = List.of(new Cover("test.csv", T.minusSeconds(3600), T.plusSeconds(3600), 1.1, 103.9, 1.4, 104.2));

    private static AisReport report(long mmsi, int secondsFromT, double lat, double lon, Double sog, Double cog) {
        return new AisReport(mmsi, T.plusSeconds(secondsFromT), lat, lon, sog, cog, null, "SHIP " + mmsi, "cargo ship");
    }

    @Test
    void takesAReportFromTheSameMomentAsItIs() {
        var ship = AisMatcher.estimate(List.of(report(1, 10, 1.25, 104.05, 0.0, 0.0)), T, false);
        assertThat(ship.lat()).isEqualTo(1.25);
        assertThat(ship.toleranceM()).isEqualTo(AisMatcher.BASE_M);
        assertThat(ship.how()).isEqualTo("reported at 02:30 UTC");
    }

    @Test
    void interpolatesBetweenReports() {
        var ship = AisMatcher.estimate(List.of(report(1, -120, 1.25, 104.05, null, null), report(1, 120, 1.25, 104.06, null, null)), T, false);
        assertThat(ship.lon()).isCloseTo(104.055, within(1e-6));
        assertThat(ship.how()).isEqualTo("between its reports at 02:28 and 02:32 UTC");
        // 1.1 km in 4 minutes: about 4.6 m/s, so a tenth of 2 minutes' travel is allowed on top
        assertThat(ship.toleranceM()).isBetween(AisMatcher.BASE_M + 50, AisMatcher.BASE_M + 60);
    }

    @Test
    void movesOnFromAnEarlierReportAndBackFromALaterOne() {
        var on = AisMatcher.estimate(List.of(report(1, -600, 1.25, 104.05, 10.0, 90.0)), T, false);
        double east = AisMatcher.metres(1.25, 104.05, on.lat(), on.lon());
        assertThat(east).isCloseTo(10 * 0.514444 * 600, within(5.0));
        assertThat(on.lon()).isGreaterThan(104.05);
        assertThat(on.how()).isEqualTo("moved on 10 min from its report at 02:20 UTC at 10.0 kn");
        assertThat(on.toleranceM()).isCloseTo(AisMatcher.BASE_M + 0.15 * east, within(1.0));

        var back = AisMatcher.estimate(List.of(report(1, 600, 1.25, 104.05, 10.0, 90.0)), T, false);
        assertThat(back.lon()).isLessThan(104.05);
        assertThat(back.how()).startsWith("moved back 10 min");
    }

    @Test
    void anUnknownSpeedOrRadarAllowsMore() {
        var unknown = AisMatcher.estimate(List.of(report(1, -300, 1.25, 104.05, null, null)), T, false);
        assertThat(unknown.toleranceM()).isEqualTo(AisMatcher.BASE_M + 300);
        assertThat(unknown.how()).contains("no speed given");

        var optical = AisMatcher.estimate(List.of(report(1, 0, 1.25, 104.05, 10.0, 90.0)), T, false);
        var radar = AisMatcher.estimate(List.of(report(1, 0, 1.25, 104.05, 10.0, 90.0)), T, true);
        assertThat(radar.toleranceM() - optical.toleranceM()).isCloseTo(AisMatcher.RADAR_SECONDS * 10 * 0.514444, within(1.0));
    }

    @Test
    void reportsOutsideTheWindowAreNotUsed() {
        assertThat(AisMatcher.estimate(List.of(report(1, -3700, 1.25, 104.05, 10.0, 90.0)), T, false)).isNull();
    }

    @Test
    void oneShipExplainsOnlyOneVessel() {
        Vessel near = new Vessel(UUID.randomUUID(), 1.25, 104.05);
        Vessel alsoNear = new Vessel(UUID.randomUUID(), 1.2515, 104.05);
        var result = AisMatcher.match(PICTURE, List.of(alsoNear, near), Map.of(1L, List.of(report(1, 0, 1.25, 104.0501, 0.0, 0.0))),
                COVER, List.of(), (lat, lon) -> false);

        VesselCheck matched = result.vessels().stream().filter(v -> v.verdict() == Verdict.MATCHED).findFirst().orElseThrow();
        assertThat(matched.detectionId()).isEqualTo(near.detectionId());
        assertThat(matched.ship().mmsi()).isEqualTo(1L);
        assertThat(matched.distanceM()).isCloseTo(11, within(2.0));
        assertThat(matched.explanation()).startsWith("Matches SHIP 1 (MMSI 1), a cargo ship.");
        VesselCheck dark = result.vessels().stream().filter(v -> v.verdict() == Verdict.DARK).findFirst().orElseThrow();
        assertThat(dark.detectionId()).isEqualTo(alsoNear.detectionId());
        assertThat(dark.explanation()).contains("matches another ship in the picture");
        assertThat(result.ships()).singleElement().satisfies(s -> assertThat(s.seen()).isEqualTo(Seen.MATCHED));
    }

    @Test
    void withoutAisDataNothingIsCalledDark() {
        var result = AisMatcher.match(PICTURE, List.of(new Vessel(UUID.randomUUID(), 1.25, 104.05)), Map.of(), List.of(), List.of(),
                (lat, lon) -> false);
        assertThat(result.covered()).isFalse();
        assertThat(result.vessels()).singleElement().satisfies(v -> {
            assertThat(v.verdict()).isEqualTo(Verdict.NO_AIS_DATA);
            assertThat(v.explanation()).contains("No AIS data");
        });
    }

    @Test
    void aisShipsNotSeenAreToldApartFromOnesAlongTheShore() {
        Map<Long, List<AisReport>> tracks = new LinkedHashMap<>();
        tracks.put(1L, List.of(report(1, 0, 1.25, 104.05, 5.0, 0.0)));
        tracks.put(2L, List.of(report(2, 0, 1.29, 104.09, 0.0, 0.0)));
        tracks.put(3L, List.of(report(3, 0, 1.5, 104.5, 5.0, 0.0))); // outside the picture
        var result = AisMatcher.match(PICTURE, List.of(), tracks, COVER, List.of(), (lat, lon) -> lat > 1.2905);
        assertThat(result.ships()).extracting(AisMatcher.Ship::mmsi, AisMatcher.Ship::seen)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(1L, Seen.NOT_SEEN), org.assertj.core.groups.Tuple.tuple(2L, Seen.NEAR_SHORE));
    }

    @Test
    void inSatelliteRadarTheShoreBandIsAsWideAsTheDetectorLeavesOut() {
        // 600 m from land: the radar detector does not look there, a close-up does
        Map<Long, List<AisReport>> tracks = Map.of(2L, List.of(report(2, 0, 1.2846, 104.09, 0.0, 0.0)));
        com.mdt.maritime.common.LandMask north = (lat, lon) -> lat > 1.29;
        assertThat(AisMatcher.match(PICTURE, List.of(), tracks, COVER, List.of(), north::isLand).ships())
                .singleElement().extracting(AisMatcher.Ship::seen).isEqualTo(Seen.NEAR_SHORE);
        Picture closeUp = new Picture(PICTURE.imageId(), T, 104.0, 1.2, 104.1, 1.3, false);
        assertThat(AisMatcher.match(closeUp, List.of(), tracks, COVER, List.of(), north::isLand).ships())
                .singleElement().extracting(AisMatcher.Ship::seen).isEqualTo(Seen.NOT_SEEN);
    }

    @Test
    void anObjectNextToATugMayBeWhatItTows() {
        AisReport tug = new AisReport(7, T, 1.25, 104.05, 4.0, 90.0, null, "ODIN", "tug");
        Vessel tug1 = new Vessel(UUID.randomUUID(), 1.25, 104.0501);
        Vessel barge = new Vessel(UUID.randomUUID(), 1.2475, 104.05);
        var result = AisMatcher.match(PICTURE, List.of(tug1, barge), Map.of(7L, List.of(tug)), COVER, List.of(), (lat, lon) -> false);

        assertThat(result.vessels()).filteredOn(v -> v.verdict() == Verdict.DARK).singleElement()
                .satisfies(v -> assertThat(v.explanation()).contains("ODIN (MMSI 7), a tug, was 280 m away")
                        .contains("may be a barge or ship that the tug tows or pushes"));
    }

    /** The demo picture with its AIS file: two ships report themselves, the small one by the slick does not. */
    @Test
    void theDemoSceneHasOneDarkVesselByTheSlick() throws Exception {
        Map<Long, List<AisReport>> tracks = new LinkedHashMap<>();
        AisCsv.read(new ByteArrayInputStream(DemoScene.aisCsv().getBytes(StandardCharsets.UTF_8)),
                r -> tracks.computeIfAbsent(r.mmsi(), k -> new ArrayList<>()).add(r));
        List<Vessel> vessels = DemoScene.OBJECTS.stream().filter(o -> o.label().equals("vessel"))
                .map(o -> new Vessel(UUID.nameUUIDFromBytes(("%s,%s".formatted(o.x(), o.y())).getBytes()), DemoScene.lat(o.y()), DemoScene.lon(o.x())))
                .toList();
        Picture picture = new Picture(UUID.randomUUID(), DemoScene.CAPTURED, DemoScene.LEFT,
                DemoScene.TOP - DemoScene.HEIGHT * DemoScene.PIXEL, DemoScene.LEFT + DemoScene.WIDTH * DemoScene.PIXEL, DemoScene.TOP, true);
        double minLat = tracks.values().stream().flatMap(List::stream).mapToDouble(AisReport::lat).min().orElseThrow();
        double maxLat = tracks.values().stream().flatMap(List::stream).mapToDouble(AisReport::lat).max().orElseThrow();
        double minLon = tracks.values().stream().flatMap(List::stream).mapToDouble(AisReport::lon).min().orElseThrow();
        double maxLon = tracks.values().stream().flatMap(List::stream).mapToDouble(AisReport::lon).max().orElseThrow();
        var cover = new Cover("demo-ais.csv", DemoScene.CAPTURED.minusSeconds(1800), DemoScene.CAPTURED.plusSeconds(1800), minLat, minLon, maxLat, maxLon);
        var slick = new Hazard("oil_spill", DemoScene.lat(DemoScene.SLICK.y()), DemoScene.lon(DemoScene.SLICK.x()));

        var result = AisMatcher.match(picture, vessels, tracks, List.of(cover), List.of(slick), new Coastline());

        assertThat(result.covered()).isTrue();
        assertThat(result.coverage()).isEqualTo("AIS from demo-ais.csv (02:00 to 03:00 UTC)");
        assertThat(result.vessels()).extracting(VesselCheck::verdict).containsExactly(Verdict.MATCHED, Verdict.MATCHED, Verdict.DARK);
        assertThat(result.vessels().get(0).ship().name()).isEqualTo("DEMO HARBOUR STAR");
        assertThat(result.vessels().get(1).ship().name()).isEqualTo("DEMO OCEAN TRADER");
        assertThat(result.vessels().get(0).distanceM()).isBetween(80.0, 140.0);
        assertThat(result.vessels().get(2).explanation()).contains("from the oil spill seen in the same picture");
        assertThat(result.ships()).extracting(AisMatcher.Ship::mmsi, AisMatcher.Ship::seen).containsExactly(
                org.assertj.core.groups.Tuple.tuple(563_999_101L, Seen.MATCHED),
                org.assertj.core.groups.Tuple.tuple(563_999_102L, Seen.MATCHED),
                org.assertj.core.groups.Tuple.tuple(563_999_103L, Seen.NOT_SEEN));
    }
}
