package com.mdt.maritime.ais;

import com.mdt.maritime.detection.Detection;

/** A vessel in a picture that no AIS ship explains. */
public record DarkVesselFound(Detection detection, String message) {
}
