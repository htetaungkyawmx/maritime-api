package com.mdt.maritime.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LoginAttemptsTest {

    /** A clock the test moves by hand. */
    private static final class Hand extends Clock {
        Instant now = Instant.parse("2026-12-10T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void locksAfterFiveWrongPasswordsUntilTheFirstIsFifteenMinutesOld() {
        Hand clock = new Hand();
        LoginAttempts attempts = new LoginAttempts(clock);
        for (int i = 0; i < 5; i++) {
            assertThat(attempts.waitFor("Kim", "10.0.0.1")).isZero();
            attempts.failed("kim ", "10.0.0.1");
            clock.now = clock.now.plusSeconds(60);
        }
        // the first failure was 5 minutes ago: 10 more minutes, from any address, whatever the case of the name
        assertThat(attempts.waitFor("KIM", "10.0.0.2")).isEqualTo(Duration.ofMinutes(10));
        assertThat(attempts.waitFor("lee", "10.0.0.1")).isZero();
        clock.now = clock.now.plus(Duration.ofMinutes(10));
        assertThat(attempts.waitFor("kim", "10.0.0.1")).isZero();
    }

    @Test
    void aRightPasswordClearsTheNameButNotTheAddress() {
        Hand clock = new Hand();
        LoginAttempts attempts = new LoginAttempts(clock);
        for (int i = 0; i < 4; i++) {
            attempts.failed("kim", "10.0.0.1");
        }
        attempts.succeeded("kim");
        attempts.failed("kim", "10.0.0.1");
        assertThat(attempts.waitFor("kim", "10.0.0.1")).isZero();
        // 5 so far from this address; 45 more names tried from it makes 50
        for (int i = 0; i < 45; i++) {
            attempts.failed("user" + i, "10.0.0.1");
        }
        assertThat(attempts.waitFor("someone", "10.0.0.1")).isEqualTo(Duration.ofMinutes(15));
        assertThat(attempts.waitFor("someone", "10.0.0.9")).isZero();
    }
}
