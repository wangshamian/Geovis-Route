package com.graphhopper.offroad;

import java.util.List;

/**
 * 单个网格或涉水设施的动态涉水评估结果。
 */
public record WaterCrossingEvaluation(
        String crossingId,
        String crossingType,
        Double lengthMeters,
        Double clearWidthMeters,
        Double clearHeightMeters,
        Double maxBridgeLoadTons,
        Double currentDepthMeters,
        Double predictedDepthMeters,
        Double flowVelocityMps,
        Double bedBearingKpa,
        Double effectiveBearingKpa,
        Double softness,
        Double entrySlopeDegrees,
        Double exitSlopeDegrees,
        Double waterRiseMetersPerHour,
        boolean blocked,
        List<String> reasons,
        List<String> warnings,
        double speedFactor,
        String source
) {
    public WaterCrossingEvaluation {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        speedFactor = Math.max(0.2, Math.min(1, speedFactor));
    }
}
