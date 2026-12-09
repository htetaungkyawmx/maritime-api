package com.mdt.maritime.drift;

import java.util.List;

/**
 * Where many runs of the drift end up, each with wind, current, leeway and start nudged within their likely errors.
 * Searchers use the areas that hold half and nine tenths of the runs instead of a single line.
 */
public record Spread(int runs, List<Hour> hours) {

    /**
     * @param area50Km2   size of the smallest area that holds half of the runs at this hour; {@code zone50} outlines it
     * @param area90Km2   the same for nine tenths of the runs
     * @param ashoreShare share of the runs that have reached land by this hour
     * @param zone50      rings of [lon, lat]; a ring inside another is a hole
     * @param points      where some of the runs are, as [lon, lat], to draw the cloud
     */
    public record Hour(int hour, double area50Km2, double area90Km2, double ashoreShare,
                       List<List<List<Double>>> zone50, List<List<List<Double>>> zone90, List<List<Double>> points) {
    }
}
