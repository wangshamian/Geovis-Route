package com.graphhopper.offroad;

/**
 * 涉水设施查询。
 */
public interface WaterCrossingProvider {
    WaterCrossing findCrossing(double lat, double lon);
}
