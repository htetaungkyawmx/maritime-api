package com.mdt.maritime.vessel;

import static org.assertj.core.api.Assertions.assertThat;

import com.mdt.maritime.ais.AisReport;
import com.mdt.maritime.common.LandMask;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PortCallsTest {

    private static final Instant T0 = Instant.parse("2026-12-06T00:00:00Z");
    /** Land west of 10.59° E, sea east of it. */
    private static final LandMask LAND = (lat, lon) -> lon < 10.59;
    private static final Ports PORTS = new Ports(List.of(
            new Ports.Place(Ports.Kind.HARBOUR, "GN1", "Test Havn", 57.72, 10.588),
            new Ports.Place(Ports.Kind.HARBOUR, "GN2", "Port Far Inland", 57.60, 10.30),
            new Ports.Place(Ports.Kind.TOWN, "GN3", "Testby", 57.60, 10.585)), LAND);

    /** Sails in at 10 knots, stays {@code stay} minutes at the spot, sails out. */
    private static List<AisReport> visit(double lat, double lon, int stayMinutes) {
        List<AisReport> track = new ArrayList<>();
        int m = 0;
        for (int i = 6; i > 0; i--, m += 5) {
            track.add(new AisReport(219000001L, T0.plus(Duration.ofMinutes(m)), lat, lon + i * 0.01, 10.0, 270.0, 270.0, "VISITOR", "70"));
        }
        for (int s = 0; s <= stayMinutes; s += 3, m += 3) {
            track.add(new AisReport(219000001L, T0.plus(Duration.ofMinutes(m)), lat, lon, 0.0, null, 270.0, "VISITOR", "70"));
        }
        for (int i = 1; i <= 6; i++, m += 5) {
            track.add(new AisReport(219000001L, T0.plus(Duration.ofMinutes(m)), lat, lon + i * 0.01, 10.0, 90.0, 90.0, "VISITOR", "70"));
        }
        return track;
    }

    @Test
    void aShipMooredAtTheCoastNextToAHarbourMakesAPortCall() {
        List<PortCalls.Call> calls = PortCalls.find(visit(57.7205, 10.5905, 120), LAND, PORTS);

        assertThat(calls).hasSize(1);
        PortCalls.Call call = calls.getFirst();
        assertThat(call.port()).isEqualTo("Test Havn");
        assertThat(call.stay()).isBetween(Duration.ofMinutes(115), Duration.ofMinutes(125));
        assertThat(call.fromStart()).isFalse();
        assertThat(call.describe()).startsWith("In port at Test Havn from 2026-12-06 00:30 to 02:3").endsWith("(2 h)");
    }

    @Test
    void aShortStopOrAStopOffTheCoastIsNoPortCall() {
        assertThat(PortCalls.find(visit(57.7205, 10.5905, 15), LAND, PORTS)).isEmpty();
        // 5 km out: at anchor off the coast, not in port
        assertThat(PortCalls.find(visit(57.7205, 10.675, 120), LAND, PORTS)).isEmpty();
    }

    @Test
    void aHarbourPlacedInlandIsLeftOutAndATownNamesTheCallInstead() {
        assertThat(Ports.inland(57.60, 10.30, LAND)).isTrue();
        assertThat(PORTS.near(57.60, 10.30)).isEmpty();

        List<PortCalls.Call> calls = PortCalls.find(visit(57.6005, 10.5905, 60), LAND, PORTS);
        assertThat(calls).extracting(PortCalls.Call::port).containsExactly("Testby");
    }

    @Test
    void theSummaryNamesFewCallsAndCountsMany() {
        PortCalls.Call skagen = new PortCalls.Call("Skagen", Ports.Kind.TOWN, 57.72, 10.59, T0, T0.plus(Duration.ofMinutes(500)), false, false);
        assertThat(Briefing.portCalls(List.of(skagen))).isEqualTo("It was in port at Skagen (8 h 20 min).");
        assertThat(Briefing.portCalls(List.of(skagen, skagen, skagen, skagen))).isEqualTo("It made 4 port calls: Skagen 4.");
    }
}
