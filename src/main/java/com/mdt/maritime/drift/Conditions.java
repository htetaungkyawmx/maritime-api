package com.mdt.maritime.drift;

/** Wind is named by where it comes FROM, current by where it goes TOWARD, as forecasts give them. */
public record Conditions(double windSpeedMps, double windFromDeg, double currentSpeedMps, double currentTowardDeg) {

    /** From the east and north parts of how fast the air and the water move, in m/s. */
    static Conditions fromMotion(double windEast, double windNorth, double currentEast, double currentNorth) {
        return new Conditions(round(Math.hypot(windEast, windNorth), 2), round(degrees(-windEast, -windNorth), 1),
                round(Math.hypot(currentEast, currentNorth), 3), round(degrees(currentEast, currentNorth), 1));
    }

    private static double degrees(double east, double north) {
        double d = Math.toDegrees(Math.atan2(east, north));
        return d < 0 ? d + 360 : d;
    }

    private static double round(double value, int digits) {
        double scale = Math.pow(10, digits);
        return Math.round(value * scale) / scale;
    }
}
