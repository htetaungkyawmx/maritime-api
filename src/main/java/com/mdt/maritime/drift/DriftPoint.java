package com.mdt.maritime.drift;

/** Expected position after some hours. The object is most likely within radiusKm of it. */
public record DriftPoint(int hour, double lat, double lon, double radiusKm, double confidence) {
}
