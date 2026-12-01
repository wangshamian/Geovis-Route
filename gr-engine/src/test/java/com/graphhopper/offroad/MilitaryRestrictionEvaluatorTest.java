package com.graphhopper.offroad;

import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.GeometryFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MilitaryRestrictionEvaluatorTest {

    @Test
    void shouldUseStricterGradientLimit() {
        MilitaryRestrictions restrictions = restrictions(30, 0.8, 0, MilitaryRestrictions.DATA_POLICY_WARN);
        MilitaryRestrictionEvaluator evaluator = new MilitaryRestrictionEvaluator(restrictions, null);

        assertThat(evaluator.effectiveMaxSlopeDegrees(20)).isCloseTo(16.699, within(0.001));
        assertThat(evaluator.effectiveMaxSlopeDegrees(10)).isEqualTo(10);
    }

    @Test
    void shouldAllowShallowFordAndRejectDeepWater() {
        MilitaryRestrictions restrictions = restrictions(30, 0.8, 0, MilitaryRestrictions.DATA_POLICY_BLOCK);
        MilitaryRestrictionEvaluator shallowEvaluator =
                new MilitaryRestrictionEvaluator(restrictions, (lat, lon) -> 0.5);
        MilitaryRestrictionEvaluator deepEvaluator =
                new MilitaryRestrictionEvaluator(restrictions, (lat, lon) -> 1.2);

        MilitaryRestrictionEvaluator.TerrainEvaluation shallow =
                shallowEvaluator.evaluate(25, 121, true, 1, "水体");
        MilitaryRestrictionEvaluator.TerrainEvaluation deep =
                deepEvaluator.evaluate(25, 121, true, 1, "水体");

        assertThat(shallow.blocked()).isFalse();
        assertThat(shallow.surfaceLabel()).isEqualTo("涉水");
        assertThat(shallow.surfaceFactor()).isEqualTo(0.35);
        assertThat(deep.blocked()).isTrue();
        assertThat(deep.reason()).isEqualTo("水深超限");
    }

    @Test
    void shouldApplyMissingWaterDepthPolicy() {
        MilitaryRestrictions block = restrictions(30, 0.8, 0, MilitaryRestrictions.DATA_POLICY_BLOCK);
        MilitaryRestrictions warn = restrictions(30, 0.8, 0, MilitaryRestrictions.DATA_POLICY_WARN);

        MilitaryRestrictionEvaluator.TerrainEvaluation blockResult =
                new MilitaryRestrictionEvaluator(block, null).evaluate(25, 121, true, 1, "水体");
        MilitaryRestrictionEvaluator.TerrainEvaluation warnResult =
                new MilitaryRestrictionEvaluator(warn, null).evaluate(25, 121, true, 1, "水体");

        assertThat(blockResult.blocked()).isTrue();
        assertThat(blockResult.reason()).isEqualTo("涉水深度缺失");
        assertThat(blockResult.warning()).isNull();
        assertThat(warnResult.blocked()).isTrue();
        assertThat(warnResult.warning()).contains("缺少水深数据");
    }

    @Test
    void shouldBlockAvoidPolygon() {
        GeometryFactory factory = new GeometryFactory();
        var avoidArea = factory.toGeometry(
                factory.createPoint(new org.locationtech.jts.geom.Coordinate(121, 25))
                        .getEnvelopeInternal());
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                0, 0.8, 0, 0, 0, 0, 0, 0, 0, 0,
                false, MilitaryRestrictions.DATA_POLICY_WARN, List.of(avoidArea),
                1, Integer.MAX_VALUE, true);

        MilitaryRestrictionEvaluator.TerrainEvaluation result =
                new MilitaryRestrictionEvaluator(restrictions, null)
                        .evaluate(25, 121, false, 1, "草地");

        assertThat(result.blocked()).isTrue();
        assertThat(result.reason()).isEqualTo("任务禁行区");
    }

    private MilitaryRestrictions restrictions(double gradient, double fordDepth, double bridgeLoad,
                                              String dataPolicy) {
        return new MilitaryRestrictions(
                gradient, fordDepth, bridgeLoad, 0, 0, 0, 0, 0, 0, 0,
                false, dataPolicy, List.of(), 1, Integer.MAX_VALUE, true);
    }

    private static org.assertj.core.data.Offset<Double> within(double value) {
        return org.assertj.core.data.Offset.offset(value);
    }
}
