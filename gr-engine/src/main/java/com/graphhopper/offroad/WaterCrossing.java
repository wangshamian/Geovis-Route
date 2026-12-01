package com.graphhopper.offroad;

import org.locationtech.jts.geom.Geometry;

import java.time.Instant;
import java.util.Map;

/**
 * 道路 ford、桥梁下穿或涵洞等涉水设施。
 */
public record WaterCrossing(
        String id,
        String crossingType,
        Geometry geometry,
        Double lengthMeters,
        Double clearWidthMeters,
        Double clearHeightMeters,
        Double maxBridgeLoadTons,
        Double depthMeters,
        Double flowVelocityMps,
        Double bedBearingKpa,
        Double softness,
        Double entrySlopeDegrees,
        Double exitSlopeDegrees,
        Double waterRiseMetersPerHour,
        String source,
        Instant observedAt,
        Instant validUntil,
        Map<String, String> attributes
) {
    public WaterCrossing {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
