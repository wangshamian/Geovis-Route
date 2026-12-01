package com.graphhopper.offroad;

import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.EnumEncodedValue;
import com.graphhopper.routing.ev.RoadEnvironment;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.util.DistanceCalcEarth;
import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.FetchMode;
import com.graphhopper.util.PointList;

import java.time.Instant;

/**
 * 在公路边几何上采样军车测试层水体 GeoTIFF，并按车辆通过性限制过滤道路。
 * 桥、隧道和渡轮忽略其下方的面状水深，但仍检查明确配置的涉水/桥涵设施。
 */
public final class RoadWaterCrossingEdgeFilter implements EdgeFilter {
    private static final double DEFAULT_SAMPLE_STEP_METERS = 25;
    private static final double DEFAULT_SPEED_KMH = 10;
    private static final int MAX_SAMPLE_POINTS = 256;

    private final WaterConditionProvider conditionProvider;
    private final WaterCrossingProvider crossingProvider;
    private final MilitaryRestrictions restrictions;
    private final Instant observationTime;
    private final double sampleStepMeters;
    private final double fallbackSpeedKmh;
    private final DecimalEncodedValue speedEncodedValue;
    private final EnumEncodedValue<RoadEnvironment> roadEnvironmentEncodedValue;
    private final WaterCrossingEvaluator evaluator = new WaterCrossingEvaluator();

    public RoadWaterCrossingEdgeFilter(WaterConditionProvider conditionProvider,
                                       WaterCrossingProvider crossingProvider,
                                       MilitaryRestrictions restrictions,
                                       Instant observationTime,
                                       double sampleStepMeters,
                                       double fallbackSpeedKmh,
                                       DecimalEncodedValue speedEncodedValue,
                                       EnumEncodedValue<RoadEnvironment> roadEnvironmentEncodedValue) {
        this.conditionProvider = conditionProvider;
        this.crossingProvider = crossingProvider;
        this.restrictions = restrictions == null ? MilitaryRestrictions.none() : restrictions;
        this.observationTime = observationTime;
        this.sampleStepMeters = sampleStepMeters > 0
                ? sampleStepMeters : DEFAULT_SAMPLE_STEP_METERS;
        this.fallbackSpeedKmh = fallbackSpeedKmh > 0
                ? fallbackSpeedKmh : DEFAULT_SPEED_KMH;
        this.speedEncodedValue = speedEncodedValue;
        this.roadEnvironmentEncodedValue = roadEnvironmentEncodedValue;
    }

    @Override
    public boolean accept(EdgeIteratorState edge) {
        PointList geometry;
        try {
            geometry = edge.fetchWayGeometry(FetchMode.ALL);
        } catch (RuntimeException ex) {
            return true;
        }
        if (geometry == null || geometry.isEmpty()) {
            return true;
        }

        RoadEnvironment environment = roadEnvironmentEncodedValue == null
                ? RoadEnvironment.ROAD : edge.get(roadEnvironmentEncodedValue);
        boolean crossingUsesRaster = environment != RoadEnvironment.BRIDGE
                && environment != RoadEnvironment.TUNNEL
                && environment != RoadEnvironment.FERRY;
        double speedKmh = speedEncodedValue == null ? fallbackSpeedKmh : edge.get(speedEncodedValue);
        if (!Double.isFinite(speedKmh) || speedKmh <= 0) {
            speedKmh = fallbackSpeedKmh;
        }

        double totalDistance = 0;
        for (int i = 1; i < geometry.size(); i++) {
            totalDistance += DistanceCalcEarth.DIST_EARTH.calcDist(
                    geometry.getLat(i - 1), geometry.getLon(i - 1),
                    geometry.getLat(i), geometry.getLon(i));
        }
        double effectiveStep = Math.max(sampleStepMeters,
                totalDistance / Math.max(1, MAX_SAMPLE_POINTS - 1));

        for (int i = 1; i < geometry.size(); i++) {
            double fromLat = geometry.getLat(i - 1);
            double fromLon = geometry.getLon(i - 1);
            double toLat = geometry.getLat(i);
            double toLon = geometry.getLon(i);
            double segmentDistance = DistanceCalcEarth.DIST_EARTH.calcDist(
                    fromLat, fromLon, toLat, toLon);
            int samples = Math.max(1, (int) Math.ceil(segmentDistance / effectiveStep));
            for (int sample = 0; sample < samples; sample++) {
                double ratio = (double) sample / samples;
                double lat = fromLat + (toLat - fromLat) * ratio;
                double lon = fromLon + (toLon - fromLon) * ratio;
                if (!isPassableAt(lat, lon, speedKmh, crossingUsesRaster)) {
                    return false;
                }
            }
        }
        return isPassableAt(
                geometry.getLat(geometry.size() - 1),
                geometry.getLon(geometry.size() - 1),
                speedKmh,
                crossingUsesRaster);
    }

    /**
     * 供单元测试和单点诊断使用；默认按道路涉水方式读取 GeoTIFF。
     */
    public boolean isPassableAt(double lat, double lon, double speedKmh) {
        return isPassableAt(lat, lon, speedKmh, true);
    }

    private boolean isPassableAt(double lat, double lon, double speedKmh,
                                 boolean crossingUsesRaster) {
        WaterCrossing crossing = crossingProvider == null
                ? null : crossingProvider.findCrossing(lat, lon);
        WaterCondition condition = crossingUsesRaster && conditionProvider != null
                ? conditionProvider.getCondition(lat, lon, observationTime)
                : null;
        if (crossing == null && (condition == null || !condition.hasWater())) {
            return true;
        }
        WaterCrossingEvaluation evaluation = evaluator.evaluate(
                condition, crossing, restrictions, speedKmh, observationTime);
        return !evaluation.blocked();
    }
}
