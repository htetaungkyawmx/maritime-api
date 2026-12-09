package com.mdt.maritime.ais;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mdt.maritime.ai.DemoScene;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AisCsvTest {

    private final List<AisReport> reports = new ArrayList<>();

    private AisCsv.Totals read(String csv) throws Exception {
        return AisCsv.read(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), reports::add);
    }

    @Test
    void readsMarineCadastreColumns() throws Exception {
        AisCsv.Totals totals = read(DemoScene.aisCsv());

        assertThat(totals.skipped()).isZero();
        assertThat(reports).hasSize(totals.rows()).hasSizeGreaterThan(300);
        AisReport first = reports.getFirst();
        assertThat(first.mmsi()).isEqualTo(563_999_101L);
        assertThat(first.at()).isEqualTo(Instant.parse("2026-12-09T02:00:00Z"));
        assertThat(first.name()).isEqualTo("DEMO HARBOUR STAR");
        assertThat(first.shipType()).isEqualTo("cargo ship");
        assertThat(first.sogKn()).isBetween(10.0, 11.0);
        assertThat(reports).extracting(AisReport::mmsi).containsOnly(563_999_101L, 563_999_102L, 563_999_103L, 563_999_104L, 563_999_105L);
    }

    @Test
    void readsDanishColumnsQuotedNamesAndDayFirstDates() throws Exception {
        read("""
                # Timestamp,Type of mobile,MMSI,Latitude,Longitude,Navigational status,ROT,SOG,COG,Heading,IMO,Callsign,Name,Ship type
                09/12/2026 02:30:05,Class A,219000001,55.6,12.6,Under way,0,11.2,90.5,91,Unknown,OXAB,"NORTH, STAR",Fishing
                """);

        assertThat(reports).singleElement().satisfies(r -> {
            assertThat(r.at()).isEqualTo(Instant.parse("2026-12-09T02:30:05Z"));
            assertThat(r.name()).isEqualTo("NORTH, STAR");
            assertThat(r.shipType()).isEqualTo("Fishing");
            assertThat(r.cogDeg()).isEqualTo(90.5);
            assertThat(r.headingDeg()).isEqualTo(91.0);
        });
    }

    @Test
    void readsOtherSeparatorsAndTimeStyles() throws Exception {
        read("""
                mmsi;time;lat;lon;speed;course
                563000001;1796783400;1,25;104,05;3,5;180
                563000002;2026-12-09 02:30:00.123456 +0000 UTC;1.26;104.06;;
                563000003;2026-12-09T09:00:00+06:30;1.27;104.07;;
                563000004;2026-12-09 02:30;1.28;104.08;;
                """);

        assertThat(reports).extracting(AisReport::at).containsExactly(
                Instant.parse("2026-12-09T02:30:00Z"), Instant.parse("2026-12-09T02:30:00.123456Z"),
                Instant.parse("2026-12-09T02:30:00Z"), Instant.parse("2026-12-09T02:30:00Z"));
        assertThat(reports.getFirst().lat()).isEqualTo(1.25);
        assertThat(reports.getFirst().sogKn()).isEqualTo(3.5);
        assertThat(reports.get(1).sogKn()).isNull();
    }

    @Test
    void skipsUnusableRowsAndBlanksNotAvailableValues() throws Exception {
        AisCsv.Totals totals = read("""
                MMSI,BaseDateTime,LAT,LON,SOG,COG,Heading,VesselName,VesselType
                12345,2026-12-09T02:30:00,1.2,104.0,1,1,1,SHORT MMSI,70
                563000001,2026-12-09T02:30:00,91,181,1,1,1,NOT AVAILABLE,70
                563000002,2026-12-09T02:30:00,0,0,1,1,1,NULL ISLAND,70
                563000003,yesterday,1.2,104.0,1,1,1,NO TIME,70
                563000004,2026-12-09T02:30:00,1.2,104.0,102.3,360,511,DEMO@@@@,30
                """);

        assertThat(totals.rows()).isEqualTo(5);
        assertThat(totals.skipped()).isEqualTo(4);
        assertThat(reports).singleElement().satisfies(r -> {
            assertThat(r.sogKn()).isNull();
            assertThat(r.cogDeg()).isNull();
            assertThat(r.headingDeg()).isNull();
            assertThat(r.name()).isEqualTo("DEMO");
            assertThat(r.shipType()).isEqualTo("fishing boat");
        });
    }

    @Test
    void saysWhichColumnIsMissing() {
        assertThatThrownBy(() -> read("mmsi,time,lon\n563000001,2026-12-09T02:30:00,104\n"))
                .isInstanceOf(AisCsv.Unreadable.class).hasMessageContaining("No lat column");
        assertThatThrownBy(() -> read("")).isInstanceOf(AisCsv.Unreadable.class).hasMessageContaining("empty");
    }
}
