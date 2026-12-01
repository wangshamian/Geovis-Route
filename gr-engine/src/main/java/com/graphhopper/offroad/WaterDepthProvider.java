package com.graphhopper.offroad;

/**
 * 水深数据提供者。返回值单位为米，null 表示当前位置没有可用的水深数据。
 */
public interface WaterDepthProvider {

    /**
     * @return 正数表示水深，null 表示无数据或当前位置不是水域
     */
    Double getWaterDepth(double lat, double lon);

    default String getSource() {
        return null;
    }

    default String getVerticalDatum() {
        return null;
    }

    default String getAttribution() {
        return null;
    }

    default String getNote() {
        return null;
    }

    default Double getResolutionMeters() {
        return null;
    }
}
