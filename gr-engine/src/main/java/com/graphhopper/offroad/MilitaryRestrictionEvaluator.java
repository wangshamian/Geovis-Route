package com.graphhopper.offroad;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;

/**
 * 将军车限制应用到单个越野网格。
 */
public final class MilitaryRestrictionEvaluator {
    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory();
    private static final String WATER_LABEL = "水体";
    private static final String FORD_LABEL = "涉水";

    private final MilitaryRestrictions restrictions;
    private final WaterDepthProvider waterDepthProvider;

    public MilitaryRestrictionEvaluator(MilitaryRestrictions restrictions,
                                        WaterDepthProvider waterDepthProvider) {
        this.restrictions = restrictions == null ? MilitaryRestrictions.none() : restrictions;
        this.waterDepthProvider = waterDepthProvider;
    }

    public double effectiveMaxSlopeDegrees(double requestedMaxSlope) {
        return restrictions.effectiveMaxSlopeDegrees(requestedMaxSlope);
    }

    /**
     * 综合坡度外的硬限制。
     *
     * @param surfaceBlocked WorldCover 是否将该地表判为禁行
     * @param surfaceFactor  WorldCover 速度折减
     * @param surfaceLabel   WorldCover 地表名称
     */
    public TerrainEvaluation evaluate(double lat, double lon, boolean surfaceBlocked,
                                      double surfaceFactor, String surfaceLabel) {
        String avoidReason = avoidAreaReason(lat, lon);
        if (avoidReason != null) {
            return new TerrainEvaluation(true, avoidReason, surfaceFactor, surfaceLabel, null, null);
        }

        Double waterDepth = waterDepthProvider == null ? null : waterDepthProvider.getWaterDepth(lat, lon);
        boolean water = WATER_LABEL.equals(surfaceLabel);
        if (waterDepth != null && waterDepth > 0) {
            if (waterDepth > restrictions.maximumFordDepthMeters()) {
                return new TerrainEvaluation(true, "水深超限", Math.min(surfaceFactor, 0.35),
                        FORD_LABEL, waterDepth, null);
            }
            // 有实测浅水数据时允许涉水，但显著降低越野速度。
            return new TerrainEvaluation(false, null, Math.min(surfaceFactor, 0.35),
                    FORD_LABEL, waterDepth, null);
        }

        if (water) {
            String reason = "涉水深度缺失";
            String warning = restrictions.blockOnMissingData()
                    ? null
                    : "水体缺少水深数据，已按地表禁行处理";
            return new TerrainEvaluation(true, reason, surfaceFactor, surfaceLabel, null, warning);
        }
        if (surfaceBlocked) {
            return new TerrainEvaluation(true, surfaceLabel == null ? "禁行地表" : surfaceLabel,
                    surfaceFactor, surfaceLabel, null, null);
        }
        return new TerrainEvaluation(false, null, surfaceFactor, surfaceLabel, null, null);
    }

    public String avoidAreaReason(double lat, double lon) {
        Point point = GEOMETRY_FACTORY.createPoint(new Coordinate(lon, lat));
        for (Geometry avoidArea : restrictions.avoidAreas()) {
            if (avoidArea != null && avoidArea.covers(point)) {
                return "任务禁行区";
            }
        }
        return null;
    }

    public record TerrainEvaluation(
            boolean blocked,
            String reason,
            double surfaceFactor,
            String surfaceLabel,
            Double waterDepth,
            String warning
    ) {
    }
}
