package com.graphhopper.offroad;

import java.time.Instant;

/**
 * 单个位置的动态涉水条件。
 */
public record WaterCondition(
        Double bedElevationMeters,
        Double waterSurfaceMeters,
        Double waterDepthMeters,
        Double flowVelocityMps,
        Double bedBearingKpa,
        Double softness,
        Double waterRiseMetersPerHour,
        Double confidence,
        String source,
        String verticalDatum,
        Instant observedAt,
        Instant validUntil,
        String warning
) {
    public boolean hasWater() {
        return waterDepthMeters != null && waterDepthMeters > 0;
    }

    public boolean isExpired(Instant time) {
        return validUntil != null && time != null && time.isAfter(validUntil);
    }

    public WaterCondition withWarning(String extraWarning) {
        if (extraWarning == null || extraWarning.isBlank()) {
            return this;
        }
        String merged = warning == null || warning.isBlank()
                ? extraWarning
                : warning + "；" + extraWarning;
        return new WaterCondition(
                bedElevationMeters,
                waterSurfaceMeters,
                waterDepthMeters,
                flowVelocityMps,
                bedBearingKpa,
                softness,
                waterRiseMetersPerHour,
                confidence,
                source,
                verticalDatum,
                observedAt,
                validUntil,
                merged);
    }
}
