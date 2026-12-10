package com.mdt.maritime.vessel;

import com.mdt.maritime.ais.AisReport;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.common.Times;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A ship's port calls, from its AIS track: stopped for at least {@link #MIN_STAY}, right at the coast, next to a known
 * harbour, port or town. A port call is part of what a ship did, not a finding: it raises nothing.
 */
final class PortCalls {

    static final double MOORED_KN = 1;
    static final Duration MIN_STAY = Duration.ofMinutes(30);
    /** Slower than {@link #MOORED_KN} but moving further than this is going somewhere slowly, not in port. */
    static final double STAY_KM = 1;
    /**
     * Land this close counts as a berth. The coastline is about 500 m off and often misses harbour basins, so not
     * much closer; ships at anchor off the coast are further out.
     */
    static final double COAST_KM = 1.5;
    /** Two stops at one port this close together are one call: a ship moving to another berth. */
    static final Duration SAME_CALL = Duration.ofHours(1);

    /**
     * @param fromStart already there at the first report, so it arrived earlier
     * @param toEnd still there at the last report
     */
    record Call(String port, Ports.Kind source, double lat, double lon, Instant arrived, Instant left, boolean fromStart,
                boolean toEnd) {

        Duration stay() {
            return Duration.between(arrived, left);
        }

        /** "In port at Skagen from 2026-12-06 06:10 to 14:30 UTC (8 h 20 min)" */
        String describe() {
            String stay = TrackAnalyser.duration(stay());
            if (fromStart && toEnd) {
                return "In port at %s for all of its AIS here, %s".formatted(port, Times.span(arrived, left));
            }
            if (fromStart) {
                return "In port at %s when its AIS here begins; left %s, after at least %s".formatted(port, Times.utc(left), stay);
            }
            if (toEnd) {
                return "Arrived in port at %s %s; still there at its last report, %s later".formatted(port, Times.utc(arrived), stay);
            }
            return "In port at %s from %s (%s)".formatted(port, Times.span(arrived, left), stay);
        }
    }

    private PortCalls() {
    }

    /** @param track one ship's reports, in time order */
    static List<Call> find(List<AisReport> track, LandMask land, Ports ports) {
        List<Call> calls = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= track.size(); i++) {
            boolean still = i < track.size() && TrackAnalyser.speed(track, i) < MOORED_KN;
            if (still && start < 0) {
                start = i;
            }
            if (!still && start >= 0) {
                call(track, start, i - 1, land, ports).ifPresent(c -> add(calls, c));
                start = -1;
            }
        }
        return calls;
    }

    private static Optional<Call> call(List<AisReport> track, int from, int to, LandMask land, Ports ports) {
        AisReport a = track.get(from);
        AisReport b = track.get(to);
        if (Duration.between(a.at(), b.at()).compareTo(MIN_STAY) < 0) {
            return Optional.empty();
        }
        double lat = 0;
        double lon = 0;
        for (int i = from; i <= to; i++) {
            lat += track.get(i).lat() / (to - from + 1);
            lon += track.get(i).lon() / (to - from + 1);
        }
        for (int i = from; i <= to; i++) {
            if (TrackAnalyser.km(lat, lon, track.get(i).lat(), track.get(i).lon()) > STAY_KM) {
                return Optional.empty();
            }
        }
        if (!atCoast(lat, lon, land)) {
            return Optional.empty();
        }
        double atLat = lat;
        double atLon = lon;
        return ports.near(lat, lon).map(p -> new Call(p.label(), p.kind(), round(atLat), round(atLon), a.at(), b.at(),
                from == 0, to == track.size() - 1));
    }

    /** Joins a stop to the last call when both are at one port with little time between: a move to another berth. */
    private static void add(List<Call> calls, Call c) {
        if (!calls.isEmpty()) {
            Call last = calls.getLast();
            if (last.port().equals(c.port()) && Duration.between(last.left(), c.arrived()).compareTo(SAME_CALL) <= 0) {
                calls.set(calls.size() - 1, new Call(last.port(), last.source(), last.lat(), last.lon(), last.arrived(), c.left(),
                        last.fromStart(), c.toEnd()));
                return;
            }
        }
        calls.add(c);
    }

    /** On land by the coastline (it misses harbour basins), or with land within {@link #COAST_KM} in 16 directions. */
    static boolean atCoast(double lat, double lon, LandMask land) {
        if (land.isLand(lat, lon)) {
            return true;
        }
        for (double r : new double[] {COAST_KM / 3, 2 * COAST_KM / 3, COAST_KM}) {
            for (int k = 0; k < 16; k++) {
                double bearing = Math.toRadians(k * 22.5);
                double dLat = r * Math.cos(bearing) / 111.195;
                double dLon = r * Math.sin(bearing) / (111.195 * Math.cos(Math.toRadians(lat)));
                if (land.isLand(lat + dLat, lon + dLon)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double round(double v) {
        return Math.round(v * 1e5) / 1e5;
    }
}
