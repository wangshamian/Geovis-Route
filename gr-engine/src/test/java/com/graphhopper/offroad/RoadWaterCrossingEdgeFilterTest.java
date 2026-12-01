package com.graphhopper.offroad;

import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.EnumEncodedValue;
import com.graphhopper.routing.ev.RoadEnvironment;
import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.FetchMode;
import com.graphhopper.util.PointList;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoadWaterCrossingEdgeFilterTest {
    private static final Instant TIME = Instant.parse("2026-11-30T12:00:00+08:00");

    @Test
    void shouldAllowShallowRasterWaterForWideVehicleBody() {
        RoadWaterCrossingEdgeFilter filter = filter(
                (lat, lon, time) -> water(0.4, 0.3, 180, 0.1), null);

        assertThat(filter.isPassableAt(25.0, 121.0, 30)).isTrue();
    }

    @Test
    void shouldBlockRasterWaterDeeperThanVehicleFordLimit() {
        RoadWaterCrossingEdgeFilter filter = filter(
                (lat, lon, time) -> water(1.2, 0.3, 180, 0.1), null);

        assertThat(filter.isPassableAt(25.0, 121.0, 30)).isFalse();
    }

    @Test
    void shouldSampleWaterInMiddleOfRoadEdge() {
        WaterConditionProvider centerWater = (lat, lon, time) ->
                lat > 25.0008 && lat < 25.0012 ? water(1.5, 0.3, 180, 0.1) : null;
        EdgeFixture fixture = edge(RoadEnvironment.ROAD);
        RoadWaterCrossingEdgeFilter filter = filter(
                centerWater, null, fixture.speed(), fixture.environment());

        assertThat(filter.accept(fixture.edge())).isFalse();
    }

    @Test
    void shouldNotTreatWaterUnderBridgeAsFord() {
        EdgeFixture fixture = edge(RoadEnvironment.BRIDGE);
        RoadWaterCrossingEdgeFilter filter = filter(
                (lat, lon, time) -> water(2.5, 0.3, 180, 0.1), null,
                fixture.speed(), fixture.environment());

        assertThat(filter.accept(fixture.edge())).isTrue();
    }

    private RoadWaterCrossingEdgeFilter filter(WaterConditionProvider conditions,
                                               WaterCrossingProvider crossings) {
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.8, 0, 10, 90, 3.4, 3.2, 8, 20, 8,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK, List.of(),
                1, Integer.MAX_VALUE, false,
                25, 1.2, 0.35, 12, 15, 0.15, 3.5, 0.1, 0.5);
        return new RoadWaterCrossingEdgeFilter(
                conditions, crossings, restrictions, TIME, 25, 30, null, null);
    }

    private RoadWaterCrossingEdgeFilter filter(WaterConditionProvider conditions,
                                               WaterCrossingProvider crossings,
                                               DecimalEncodedValue speed,
                                               EnumEncodedValue<RoadEnvironment> environment) {
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.8, 0, 10, 90, 3.4, 3.2, 8, 20, 8,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK, List.of(),
                1, Integer.MAX_VALUE, false,
                25, 1.2, 0.35, 12, 15, 0.15, 3.5, 0.1, 0.5);
        return new RoadWaterCrossingEdgeFilter(
                conditions, crossings, restrictions, TIME, 25, 30, speed, environment);
    }

    private WaterCondition water(double depth, double flow, double bearing, double softness) {
        return new WaterCondition(
                -1.0, -1.0 + depth, depth, flow, bearing, softness, 0.04,
                0.9, "test GeoTIFF", "test datum", TIME, TIME.plusSeconds(3600), null);
    }

    @SuppressWarnings("unchecked")
    private EdgeFixture edge(RoadEnvironment environment) {
        PointList points = new PointList(2, false);
        points.add(25.0, 121.0);
        points.add(25.002, 121.0);
        EdgeIteratorState edge = mock(EdgeIteratorState.class);
        DecimalEncodedValue speed = mock(DecimalEncodedValue.class);
        EnumEncodedValue<RoadEnvironment> roadEnvironment = mock(EnumEncodedValue.class);
        when(edge.fetchWayGeometry(FetchMode.ALL)).thenReturn(points);
        when(edge.get(speed)).thenReturn(30.0);
        when(edge.get(roadEnvironment)).thenReturn(environment);
        return new EdgeFixture(edge, speed, roadEnvironment);
    }

    private record EdgeFixture(
            EdgeIteratorState edge,
            DecimalEncodedValue speed,
            EnumEncodedValue<RoadEnvironment> environment
    ) {
    }
}
