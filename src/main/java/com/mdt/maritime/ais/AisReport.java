package com.mdt.maritime.ais;

import java.time.Instant;

/**
 * One position a ship broadcast over AIS.
 *
 * @param sogKn speed over ground in knots, or null if the ship did not say
 * @param cogDeg course over ground: the direction it moves in, degrees from north, or null
 * @param headingDeg where the bow points, or null
 */
public record AisReport(long mmsi, Instant at, double lat, double lon, Double sogKn, Double cogDeg, Double headingDeg,
                        String name, String shipType) {
}
