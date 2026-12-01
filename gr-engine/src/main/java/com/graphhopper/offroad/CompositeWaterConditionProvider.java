package com.graphhopper.offroad;

import java.time.Instant;

/**
 * 优先使用正式多图层条件，缺失时回退到旧水深数据。
 */
public final class CompositeWaterConditionProvider implements WaterConditionProvider {
    private final WaterConditionProvider primary;
    private final WaterConditionProvider fallback;

    public CompositeWaterConditionProvider(WaterConditionProvider primary,
                                           WaterConditionProvider fallback) {
        this.primary = primary;
        this.fallback = fallback;
    }

    @Override
    public WaterCondition getCondition(double lat, double lon, Instant time) {
        WaterCondition condition = primary == null ? null : primary.getCondition(lat, lon, time);
        if (condition != null) {
            return condition;
        }
        return fallback == null ? null : fallback.getCondition(lat, lon, time);
    }
}
