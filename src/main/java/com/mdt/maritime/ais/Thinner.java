package com.mdt.maritime.ais;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** Keeps at most one report per ship every so often: receivers can hear a ship every few seconds. */
final class Thinner {

    private final Duration every;
    private final Map<Long, Instant> lastKept = new HashMap<>();
    private int dropped;

    Thinner(Duration every) {
        this.every = every;
    }

    boolean keep(long mmsi, Instant at) {
        Instant kept = lastKept.get(mmsi);
        if (kept != null && Duration.between(kept, at).abs().compareTo(every) < 0) {
            dropped++;
            return false;
        }
        lastKept.put(mmsi, at);
        return true;
    }

    int dropped() {
        return dropped;
    }
}
