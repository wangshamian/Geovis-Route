package com.graphhopper.offroad;

import org.locationtech.jts.geom.Geometry;

import java.util.List;
import java.util.Locale;

/**
 * 军车在越野与混合路由中使用的统一限制。
 * <p>
 * 坡度为百分比，水深为米，重量为吨。未设置的物理限制使用 0，
 * {@code maxOffroadRatio=1} 与 {@code maxModeSwitches=Integer.MAX_VALUE} 表示不限制。
 */
public record MilitaryRestrictions(
        double maximumGradientPercent,
        double maximumFordDepthMeters,
        double maximumBridgeLoadTons,
        double maxLateralSlopeDegrees,
        double minGroundBearingKpa,
        double heightMeters,
        double widthMeters,
        double lengthMeters,
        double weightTons,
        double axleLoadTons,
        boolean hazmat,
        String dataPolicy,
        List<Geometry> avoidAreas,
        double maxOffroadRatio,
        int maxModeSwitches,
        boolean allowOffroadBypass,
        double maximumFordLengthMeters,
        double maximumFlowVelocityMps,
        double maximumBedSoftness,
        double maximumEntrySlopeDegrees,
        double maximumExitSlopeDegrees,
        double maximumWaterRiseMetersPerHour,
        double minimumCrossingWidthMeters,
        double safetyMarginDepthMeters,
        double safetyMarginWidthMeters
) {
    public static final String DATA_POLICY_WARN = "warn";
    public static final String DATA_POLICY_BLOCK = "block";

    public MilitaryRestrictions {
        dataPolicy = dataPolicy == null || dataPolicy.isBlank()
                ? DATA_POLICY_WARN
                : dataPolicy.trim().toLowerCase(Locale.ROOT);
        if (!DATA_POLICY_WARN.equals(dataPolicy) && !DATA_POLICY_BLOCK.equals(dataPolicy)) {
            throw new IllegalArgumentException("data_policy 仅支持 warn、block");
        }
        avoidAreas = avoidAreas == null ? List.of() : List.copyOf(avoidAreas);
        maxOffroadRatio = Double.isNaN(maxOffroadRatio) || maxOffroadRatio < 0
                ? 1
                : Math.min(1, maxOffroadRatio);
        maxModeSwitches = Math.max(0, maxModeSwitches);
    }

    public static MilitaryRestrictions none() {
        return new MilitaryRestrictions(
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                false, DATA_POLICY_WARN, List.of(), 1, Integer.MAX_VALUE, true,
                0, 0, 1, 0, 0, 0, 0, 0, 0);
    }

    /**
     * 兼容先前只包含基础军车限制的构造方式。
     */
    public MilitaryRestrictions(
            double maximumGradientPercent,
            double maximumFordDepthMeters,
            double maximumBridgeLoadTons,
            double maxLateralSlopeDegrees,
            double minGroundBearingKpa,
            double heightMeters,
            double widthMeters,
            double lengthMeters,
            double weightTons,
            double axleLoadTons,
            boolean hazmat,
            String dataPolicy,
            List<Geometry> avoidAreas,
            double maxOffroadRatio,
            int maxModeSwitches,
            boolean allowOffroadBypass) {
        this(maximumGradientPercent, maximumFordDepthMeters, maximumBridgeLoadTons,
                maxLateralSlopeDegrees, minGroundBearingKpa, heightMeters, widthMeters,
                lengthMeters, weightTons, axleLoadTons, hazmat, dataPolicy, avoidAreas,
                maxOffroadRatio, maxModeSwitches, allowOffroadBypass,
                0, 0, 1, 0, 0, 0, 0, 0, 0);
    }

    public boolean blockOnMissingData() {
        return DATA_POLICY_BLOCK.equals(dataPolicy);
    }

    /**
     * 合并请求的 max_slope（度）与军车 maximum_gradient（%），取更严格的阈值。
     */
    public double effectiveMaxSlopeDegrees(double requestedMaxSlope) {
        if (maximumGradientPercent <= 0) {
            return requestedMaxSlope;
        }
        double vehicleLimit = Math.toDegrees(Math.atan(maximumGradientPercent / 100.0));
        return Math.min(requestedMaxSlope, vehicleLimit);
    }

    public boolean hasGroundBearingRequirement() {
        return minGroundBearingKpa > 0;
    }

    public boolean hasLateralSlopeRequirement() {
        return maxLateralSlopeDegrees > 0;
    }

    public boolean hasFlowVelocityLimit() {
        return maximumFlowVelocityMps > 0;
    }

    public boolean hasFordLengthLimit() {
        return maximumFordLengthMeters > 0;
    }

    public boolean hasWaterRiseLimit() {
        return maximumWaterRiseMetersPerHour > 0;
    }
}
