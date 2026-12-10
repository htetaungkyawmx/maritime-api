package com.mdt.maritime.ais;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ThinnerTest {

    private static final Instant T0 = Instant.parse("2026-12-06T12:00:00Z");

    @Test
    void keepsOneReportPerShipAMinute() {
        Thinner thin = new Thinner(Duration.ofMinutes(1));
        assertThat(thin.keep(1, T0)).isTrue();
        assertThat(thin.keep(1, T0.plusSeconds(10))).isFalse();
        assertThat(thin.keep(2, T0.plusSeconds(10))).as("another ship").isTrue();
        assertThat(thin.keep(1, T0.plusSeconds(59))).isFalse();
        assertThat(thin.keep(1, T0.plusSeconds(60))).isTrue();
        assertThat(thin.keep(1, T0.plusSeconds(30))).as("out of order, near the last kept").isFalse();
        assertThat(thin.dropped()).isEqualTo(3);
    }
}
