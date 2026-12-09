package com.mdt.maritime.drift;

/** Wind and current at any place, for each hour. Hour 0 is the hour the object was seen in. */
@FunctionalInterface
public interface ConditionsField {

    Conditions at(double lat, double lon, int hour);

    static ConditionsField constant(Conditions conditions) {
        return (lat, lon, hour) -> conditions;
    }
}
