package com.graphhopper.offroad;

import java.time.Instant;

/**
 * 将旧的直接水深提供者适配为 WaterConditionProvider。
 */
public final class DirectWaterDepthConditionProvider implements WaterConditionProvider {
    private final WaterDepthProvider waterDepthProvider;

    public DirectWaterDepthConditionProvider(WaterDepthProvider waterDepthProvider) {
        this.waterDepthProvider = waterDepthProvider;
    }

    @Override
    public WaterCondition getCondition(double lat, double lon, Instant time) {
        if (waterDepthProvider == null) {
            return null;
        }
        Double depth = waterDepthProvider.getWaterDepth(lat, lon);
        if (depth == null) {
            return null;
        }
        return new WaterCondition(
                null,
                null,
                depth,
                null,
                null,
                null,
                null,
                null,
                waterDepthProvider.getSource(),
                waterDepthProvider.getVerticalDatum(),
                null,
                null,
                null);
    }
}
