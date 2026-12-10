package com.mdt.maritime.vessel;

/** Published when behaviour worth a second look is stored, whether found for the first time or checked again. */
public record SuspiciousBehaviour(VesselEvent event) {
}
