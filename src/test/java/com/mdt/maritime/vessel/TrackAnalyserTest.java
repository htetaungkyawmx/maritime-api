package com.mdt.maritime.vessel;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ais.AisReport;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.vessel.TrackAnalyser.Event;
import com.mdt.maritime.vessel.TrackAnalyser.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Made-up tracks in the open sea east of Singapore; land is anything north of 1.5°N. */
class TrackAnalyserTest {

    private static final Instant T0 = Instant.parse("2026-11-20T00:00:00Z");
    private static final LandMask LAND = (lat, lon) -> lat > 1.5;

    /** Reports every {@code everyMin} minutes from {@code fromMin} to {@code toMin}, sailing east at {@code kn}. */
    private static List<AisReport> sail(long mmsi, String name, String type, double lat, double lon, double kn,
                                        int fromMin, int toMin, int everyMin) {
        List<AisReport> track = new ArrayList<>();
        for (int m = fromMin; m <= toMin; m += everyMin) {
            double km = kn * 1.852 * (m - fromMin) / 60;
            track.add(new AisReport(mmsi, T0.plus(Duration.ofMinutes(m)), lat, lon + km / 111.195, kn, 90.0, 90.0, name, type));
        }
        return track;
    }

    private static List<Event> analyse(List<AisReport>... tracks) {
        Map<Long, List<AisReport>> byShip = new LinkedHashMap<>();
        for (List<AisReport> t : tracks) {
            byShip.computeIfAbsent(t.getFirst().mmsi(), k -> new ArrayList<>()).addAll(t);
        }
        byShip.values().forEach(t -> t.sort(java.util.Comparator.comparing(AisReport::at)));
        return TrackAnalyser.analyse(byShip, LAND);
    }

    /** AIS received for 1.0–1.4°N, 104.0–104.6°E all day, as when a day is loaded for one area. */
    private static final TrackAnalyser.Listened ONE_AREA = TrackAnalyser.Listened.of(List.of(
            new TrackAnalyser.Area(T0, T0.plus(Duration.ofDays(1)), 1.0, 104.0, 1.4, 104.6)));

    private static List<Event> gaps(List<AisReport> track) {
        return TrackAnalyser.gaps(track, LAND, ONE_AREA);
    }

    @Test
    void aShipThatLeftTheAreaReceivedIsNotTakenForSilence() {
        // last heard 1 km inside the east edge at 12 knots, heard again there three hours later
        List<AisReport> ferry = new ArrayList<>(sail(1, "FERRY", "60", 1.2, 104.59, 12, 0, 0, 1));
        ferry.addAll(sail(1, "FERRY", "60", 1.2, 104.59, 12, 180, 180, 1));
        assertThat(gaps(ferry)).isEmpty();

        // well inside, but at 12 knots five hours is enough to go out and come back
        List<AisReport> fast = new ArrayList<>(sail(2, "FAST", "70", 1.2, 104.3, 12, 0, 0, 1));
        fast.addAll(sail(2, "FAST", "70", 1.2, 104.3, 12, 300, 300, 1));
        assertThat(gaps(fast)).isEmpty();
        assertThat(TrackAnalyser.gaps(fast, LAND)).as("with AIS heard everywhere").hasSize(1);
    }

    @Test
    void aShipSilentAtAnchorWellInsideTheAreaReceivedIsAGap() {
        List<AisReport> anchored = new ArrayList<>(sail(3, "WAITING", "80", 1.2, 104.3, 0, 0, 60, 3));
        anchored.addAll(sail(3, "WAITING", "80", 1.2, 104.3, 0, 360, 420, 3));

        assertThat(gaps(anchored)).singleElement().satisfies(e -> assertThat(e.explanation().factors())
                .anySatisfy(f -> assertThat(f.value()).startsWith("Went silent 22.2 km and came back 22.2 km inside the area")));
    }

    @Test
    void ordinaryTrafficRaisesNothing() {
        assertThat(analyse(sail(1, "OCEAN STAR", "70", 1.2, 104.3, 12, 0, 600, 3),
                sail(2, "BLUE WAVE", "80", 1.1, 104.3, 14, 0, 600, 3))).isEmpty();
    }

    @Test
    void findsAShipThatWentSilentAtSeaAndStoppedWhileSilent() {
        List<AisReport> track = new ArrayList<>(sail(1, "OCEAN STAR", "70", 1.2, 104.3, 12, 0, 60, 3));
        // silent for 5 hours, then seen again 1 km away: at 12 knots it should have been 110 km on
        track.addAll(sail(1, "OCEAN STAR", "70", 1.2, 104.3 + 23.0 / 111.195, 12, 360, 420, 3));

        assertThat(analyse(track)).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(Kind.AIS_GAP);
            assertThat(e.name()).isEqualTo("OCEAN STAR");
            assertThat(e.start()).isEqualTo(T0.plusSeconds(3600));
            assertThat(e.end()).isEqualTo(T0.plusSeconds(6 * 3600));
            assertThat(e.confidence()).isGreaterThanOrEqualTo(0.65);
            assertThat(e.explanation().summary()).startsWith("AIS silent for 5 h at sea");
            assertThat(e.explanation().factors()).anySatisfy(f -> assertThat(f.value()).contains("it stopped or went somewhere"));
        });
    }

    @Test
    void silenceNearTheCoastIsNotAnAlarm() {
        List<AisReport> track = new ArrayList<>(sail(1, "HARBOUR", "70", 1.47, 104.3, 0, 0, 60, 3));
        track.addAll(sail(1, "HARBOUR", "70", 1.47, 104.3, 0, 400, 460, 3));
        assertThat(analyse(track)).extracting(Event::kind).doesNotContain(Kind.AIS_GAP);
    }

    @Test
    void findsTwoShipsSideBySideAtSeaForHoursAndCountsATankerAgainstThem() {
        List<AisReport> tanker = sail(1, "DARK HORSE", "80", 1.2, 104.3, 0.5, 0, 240, 3);
        List<AisReport> other = sail(2, "NIGHT OWL", "70", 1.2 + 0.2 / 111.195, 104.3, 0.5, 0, 240, 3);
        List<AisReport> passing = sail(3, "FERRY", "60", 1.2 + 0.3 / 111.195, 104.2, 15, 0, 240, 3);

        List<Event> found = analyse(tanker, other, passing);

        assertThat(found).filteredOn(e -> e.kind() == Kind.MEETING).singleElement().satisfies(e -> {
            assertThat(e.mmsi()).isEqualTo(1);
            assertThat(e.otherMmsi()).isEqualTo(2);
            // ends with the last reports, not 30 minutes later when their last positions stop being held
            assertThat(e.start()).isEqualTo(T0);
            assertThat(e.end()).isEqualTo(T0.plus(Duration.ofHours(4)));
            assertThat(e.explanation().factors()).anySatisfy(f -> assertThat(f.value()).endsWith("for 4 h, from 2026-11-20 00:00 to 04:00 UTC"));
            assertThat(e.confidence()).isGreaterThanOrEqualTo(0.75);
            assertThat(e.explanation().factors()).anySatisfy(f -> assertThat(f.value()).contains("A tanker is involved"));
        });
        // both also waited at sea
        assertThat(found).filteredOn(e -> e.kind() == Kind.LOITERING).extracting(Event::mmsi).containsExactlyInAnyOrder(1L, 2L);
    }

    @Test
    void aTugAlongsideAShipIsItsWork() {
        List<AisReport> ship = sail(1, "BIG SHIP", "70", 1.2, 104.3, 0.5, 0, 240, 3);
        List<AisReport> tug = sail(2, "TUG ONE", "52", 1.2 + 0.1 / 111.195, 104.3, 0.5, 0, 240, 3);
        assertThat(analyse(ship, tug)).extracting(Event::kind).doesNotContain(Kind.MEETING);
    }

    @Test
    void findsPositionsNoShipCouldSailAndChangedNames() {
        List<AisReport> track = new ArrayList<>(sail(1, "FIRST NAME", "70", 1.2, 104.3, 10, 0, 30, 3));
        track.add(new AisReport(1, T0.plus(Duration.ofMinutes(33)), 1.0, 104.9, 10.0, 90.0, 90.0, "SECOND NAME", "70"));

        List<Event> found = analyse(track);

        assertThat(found).extracting(Event::kind).containsExactlyInAnyOrder(Kind.POSITION_JUMP, Kind.IDENTITY_CHANGE);
        assertThat(found).filteredOn(e -> e.kind() == Kind.POSITION_JUMP).singleElement()
                .satisfies(e -> assertThat(e.explanation().summary()).contains("spoofing"));
        assertThat(found).filteredOn(e -> e.kind() == Kind.IDENTITY_CHANGE).singleElement()
                .satisfies(e -> assertThat(e.explanation().factors().getFirst().value()).isEqualTo("FIRST NAME, then SECOND NAME"));
    }
}
