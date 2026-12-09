package com.mdt.maritime.common;

@FunctionalInterface
public interface LandMask {
    boolean isLand(double lat, double lon);
}
