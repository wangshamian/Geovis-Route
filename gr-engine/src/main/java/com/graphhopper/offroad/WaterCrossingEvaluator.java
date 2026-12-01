package com.graphhopper.offroad;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 将水深、流速、河床、坡度和宽度限制组合为涉水通行结论。
 */
public final class WaterCrossingEvaluator {

    public WaterCrossingEvaluation evaluate(WaterCondition condition,
                                            WaterCrossing crossing,
                                            MilitaryRestrictions restrictions,
                                            double vehicleSpeedKmh,
                                            Instant time) {
        MilitaryRestrictions effectiveRestrictions =
                restrictions == null ? MilitaryRestrictions.none() : restrictions;
        List<String> reasons = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean hasCrossingDefinition = crossing != null;
        boolean fordLike = crossing == null || isFordLike(crossing.crossingType());
        boolean verticalClearance = crossing != null && requiresVerticalClearance(crossing.crossingType());
        boolean structuralLoad = crossing != null && requiresStructuralLoad(crossing.crossingType());

        Double depth = first(crossing == null ? null : crossing.depthMeters(),
                condition == null ? null : condition.waterDepthMeters());
        Double flow = first(crossing == null ? null : crossing.flowVelocityMps(),
                condition == null ? null : condition.flowVelocityMps());
        Double bearing = first(crossing == null ? null : crossing.bedBearingKpa(),
                condition == null ? null : condition.bedBearingKpa());
        Double softness = first(crossing == null ? null : crossing.softness(),
                condition == null ? null : condition.softness());
        Double rise = first(crossing == null ? null : crossing.waterRiseMetersPerHour(),
                condition == null ? null : condition.waterRiseMetersPerHour());
        Double length = crossing == null ? null : crossing.lengthMeters();
        Double width = crossing == null ? null : crossing.clearWidthMeters();
        Double clearHeight = crossing == null ? null : crossing.clearHeightMeters();
        Double maxBridgeLoad = crossing == null ? null : crossing.maxBridgeLoadTons();
        Double entrySlope = fordLike && crossing != null ? crossing.entrySlopeDegrees() : null;
        Double exitSlope = fordLike && crossing != null ? crossing.exitSlopeDegrees() : null;
        Double effectiveBearing = bearing == null
                ? null : bearing * (1 - (softness == null ? 0 : softness));

        double predictedDepth = depth == null ? 0 : depth + effectiveRestrictions.safetyMarginDepthMeters();
        if (rise != null && rise > 0 && length != null && vehicleSpeedKmh > 0) {
            double seconds = length / (vehicleSpeedKmh / 3.6);
            predictedDepth += rise * seconds / 3600;
        }

        if (fordLike) {
            checkMaximum(reasons, "预测水深", predictedDepth,
                    effectiveRestrictions.maximumFordDepthMeters(), depth != null);
            checkMaximum(reasons, "涉水长度", length,
                    effectiveRestrictions.maximumFordLengthMeters(), length != null);
            checkMaximum(reasons, "水流速度", flow,
                    effectiveRestrictions.maximumFlowVelocityMps(), flow != null);
            checkMaximum(reasons, "河床软化程度", softness,
                    effectiveRestrictions.maximumBedSoftness(), softness != null);
            checkMaximum(reasons, "入口坡度", entrySlope,
                    effectiveRestrictions.maximumEntrySlopeDegrees(), entrySlope != null);
            checkMaximum(reasons, "出口坡度", exitSlope,
                    effectiveRestrictions.maximumExitSlopeDegrees(), exitSlope != null);
            checkMaximum(reasons, "水位上涨速度", rise,
                    effectiveRestrictions.maximumWaterRiseMetersPerHour(), rise != null);
            requireIfLimited(reasons, warnings, effectiveRestrictions,
                    depth, effectiveRestrictions.maximumFordDepthMeters(), "水深");
            if (hasCrossingDefinition) {
                requireIfLimited(reasons, warnings, effectiveRestrictions,
                        length, effectiveRestrictions.maximumFordLengthMeters(), "涉水长度");
            }
            requireIfLimited(reasons, warnings, effectiveRestrictions,
                    flow, effectiveRestrictions.maximumFlowVelocityMps(), "流速");
            requireIfLimited(reasons, warnings, effectiveRestrictions,
                    softness, effectiveRestrictions.maximumBedSoftness() < 1
                            ? effectiveRestrictions.maximumBedSoftness() : 0, "河床软化程度");
            if (hasCrossingDefinition) {
                requireIfLimited(reasons, warnings, effectiveRestrictions,
                        entrySlope, effectiveRestrictions.maximumEntrySlopeDegrees(), "入口坡度");
                requireIfLimited(reasons, warnings, effectiveRestrictions,
                        exitSlope, effectiveRestrictions.maximumExitSlopeDegrees(), "出口坡度");
            }
            requireIfLimited(reasons, warnings, effectiveRestrictions,
                    rise, effectiveRestrictions.maximumWaterRiseMetersPerHour(), "水位上涨速度");
            if (effectiveRestrictions.minGroundBearingKpa() > 0) {
                if (effectiveBearing == null) {
                    missing(reasons, warnings, effectiveRestrictions, "河床承载力");
                } else if (effectiveBearing < effectiveRestrictions.minGroundBearingKpa()) {
                    reasons.add(String.format("有效河床承载力 %.1f kPa 低于要求 %.1f kPa",
                            effectiveBearing, effectiveRestrictions.minGroundBearingKpa()));
                }
            }
        }

        double requiredWidth = Math.max(
                effectiveRestrictions.minimumCrossingWidthMeters(),
                effectiveRestrictions.widthMeters() > 0
                        ? effectiveRestrictions.widthMeters()
                                + 2 * effectiveRestrictions.safetyMarginWidthMeters()
                        : 0);
        // GeoTIFF 只提供连续水体的深度、流速和河床条件，净宽需由明确的涉水设施数据提供。
        if (hasCrossingDefinition && requiredWidth > 0) {
            if (width == null) {
                missing(reasons, warnings, effectiveRestrictions, "涉水点或桥涵净宽");
            } else if (width < requiredWidth) {
                reasons.add(String.format("净宽 %.2f m 小于要求 %.2f m", width, requiredWidth));
            }
        }
        if (verticalClearance && effectiveRestrictions.heightMeters() > 0) {
            if (clearHeight == null) {
                missing(reasons, warnings, effectiveRestrictions, "桥涵净高");
            } else if (clearHeight < effectiveRestrictions.heightMeters()) {
                reasons.add(String.format("净高 %.2f m 小于车高 %.2f m",
                        clearHeight, effectiveRestrictions.heightMeters()));
            }
        }
        if (structuralLoad && effectiveRestrictions.weightTons() > 0) {
            if (maxBridgeLoad == null) {
                missing(reasons, warnings, effectiveRestrictions, "桥梁或涵洞承载");
            } else if (maxBridgeLoad < effectiveRestrictions.weightTons()) {
                reasons.add(String.format("桥梁承载 %.1f t 小于车辆重量 %.1f t",
                        maxBridgeLoad, effectiveRestrictions.weightTons()));
            }
        }

        if (condition != null) {
            if (condition.warning() != null) {
                warnings.add(condition.warning());
            }
            if (condition.isExpired(time)) {
                if (MilitaryRestrictions.DATA_POLICY_BLOCK.equals(effectiveRestrictions.dataPolicy())) {
                    reasons.add("水位或水条件已过期");
                } else {
                    warnings.add("水位或水条件已过期");
                }
            }
        }
        if (crossing != null && crossing.validUntil() != null
                && time != null && time.isAfter(crossing.validUntil())) {
            if (MilitaryRestrictions.DATA_POLICY_BLOCK.equals(effectiveRestrictions.dataPolicy())) {
                reasons.add("涉水设施调查数据已过期");
            } else {
                warnings.add("涉水设施调查数据已过期");
            }
        }

        double speedFactor = fordLike
                ? speedFactor(depth, predictedDepth, flow, softness, effectiveRestrictions)
                : 1;
        String source = crossing != null && crossing.source() != null
                ? crossing.source()
                : condition == null ? null : condition.source();
        String id = crossing != null ? crossing.id() : null;
        String type = crossing != null ? crossing.crossingType() : "dynamic_raster";
        return new WaterCrossingEvaluation(
                id,
                type,
                length,
                width,
                clearHeight,
                maxBridgeLoad,
                depth,
                depth == null ? null : predictedDepth,
                flow,
                bearing,
                effectiveBearing,
                softness,
                entrySlope,
                exitSlope,
                rise,
                !reasons.isEmpty(),
                reasons,
                warnings,
                speedFactor,
                source);
    }

    private void checkMaximum(List<String> reasons, String label, Double actual,
                              double limit, boolean dataPresent) {
        if (limit <= 0) {
            return;
        }
        if (!dataPresent || actual == null) {
            return;
        }
        if (actual > limit) {
            reasons.add(String.format("%s %.2f 超过限制 %.2f", label, actual, limit));
        }
    }

    private void missing(List<String> reasons, List<String> warnings,
                         MilitaryRestrictions restrictions, String label) {
        if (MilitaryRestrictions.DATA_POLICY_BLOCK.equals(restrictions.dataPolicy())) {
            reasons.add(label + "数据缺失");
        } else {
            warnings.add(label + "数据缺失");
        }
    }

    private void requireIfLimited(List<String> reasons, List<String> warnings,
                                  MilitaryRestrictions restrictions, Double value,
                                  double limit, String label) {
        if (limit > 0 && value == null) {
            missing(reasons, warnings, restrictions, label);
        }
    }

    private double speedFactor(Double depth, double predictedDepth, Double flow,
                               Double softness, MilitaryRestrictions restrictions) {
        double factor = 1;
        if (restrictions.maximumFordDepthMeters() > 0 && depth != null) {
            factor -= 0.40 * Math.min(1, predictedDepth / restrictions.maximumFordDepthMeters());
        }
        if (restrictions.maximumFlowVelocityMps() > 0 && flow != null) {
            double ratio = Math.min(1, flow / restrictions.maximumFlowVelocityMps());
            factor -= 0.30 * ratio * ratio;
        }
        if (softness != null) {
            factor -= 0.20 * Math.min(1, Math.max(0, softness));
        }
        return Math.max(0.25, factor);
    }

    private boolean isFordLike(String type) {
        if (type == null) {
            return true;
        }
        String normalized = type.toLowerCase();
        return normalized.contains("ford")
                || normalized.contains("causeway")
                || normalized.contains("wade")
                || normalized.contains("low_water");
    }

    private boolean requiresVerticalClearance(String type) {
        String normalized = type == null ? "" : type.toLowerCase();
        return normalized.contains("bridge_underpass")
                || normalized.contains("underpass")
                || normalized.contains("culvert")
                || normalized.contains("tunnel");
    }

    private boolean requiresStructuralLoad(String type) {
        String normalized = type == null ? "" : type.toLowerCase();
        return normalized.contains("bridge")
                || normalized.contains("causeway")
                || normalized.contains("culvert");
    }

    private static Double first(Double preferred, Double fallback) {
        return preferred != null ? preferred : fallback;
    }
}
