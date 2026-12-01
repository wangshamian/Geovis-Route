package com.graphhopper.offroad;

import java.time.Instant;

/**
 * 动态涉水条件提供者。
 */
public interface WaterConditionProvider {

    /**
     * @return null 表示当前位置没有水域条件数据
     */
    WaterCondition getCondition(double lat, double lon, Instant time);
}
