package com.graphhopper.offroad;

import com.graphhopper.GHRequest;
import com.graphhopper.OffRoadResponse;
import com.graphhopper.reader.dem.ElevationProvider;
import com.graphhopper.offroad.util.GeoBounds;
import com.graphhopper.util.shapes.GHPoint;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OffRoaderMilitaryRestrictionsTest {
    private static final ObstacleProvider ALL_WATER = new ObstacleProvider() {
        @Override
        public boolean isBlocked(double lat, double lon) {
            return true;
        }

        @Override
        public String surfaceName(double lat, double lon) {
            return "水体";
        }

        @Override
        public double speedFactor(double lat, double lon) {
            return 1;
        }
    };

    @Test
    void shouldBlockWaterDeeperThanFordLimit() {
        OffRoadResponse response = route(1.5);

        assertThat(response.getOffRoadPoints().isEmpty()).isTrue();
        assertThat(response.getBarrierCount()).isGreaterThan(0);
        assertThat(response.getBlockedSurfaceCounts()).containsKey("水深超限");
    }

    @Test
    void shouldAllowWaterShallowEnoughToFord() {
        OffRoadResponse response = route(0.4);

        assertThat(response.getOffRoadPoints().isEmpty()).isFalse();
        assertThat(response.getPathSurfaces())
                .anyMatch(surface -> "涉水".equals(surface.getLabel()));
    }

    @Test
    void shouldRejectHybridRouteAboveOffroadRatio() {
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.5, 0, 0, 0, 0, 0, 0, 0, 0,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK,
                List.of(), 0.5, Integer.MAX_VALUE, false);
        RoadAccessProvider noRoads = new RoadAccessProvider() {
            @Override
            public RoadAccess getRoad(double lat, double lon) {
                return null;
            }
        };
        OffRoader offRoader = new OffRoader(ElevationProvider.NOOP, noRoads);
        offRoader.setMilitaryRestrictions(restrictions);

        GHRequest request = new GHRequest(List.of(
                new GHPoint(25.00, 121.00),
                new GHPoint(25.01, 121.01)));
        request.putHint("grid_interval", 100);
        request.putHint("max_slope", 20);
        request.putHint("max_cells", 10_000);
        request.putHint("timeout_ms", 10_000);
        request.putHint("hybrid", true);
        OffRoadResponse response = offRoader.offroad(request);

        assertThat(response.getOffRoadPoints().isEmpty()).isTrue();
        assertThat(response.getConstraintViolations())
                .anyMatch(item -> item.contains("最大越野比例"));
    }

    @Test
    void shouldApplyMilitaryGradientAsHardLimit() {
        ElevationProvider steepTerrain = new ElevationProvider() {
            @Override
            public double getEle(double lat, double lon) {
                return (lon - 121) * 58_000;
            }

            @Override
            public boolean canInterpolate() {
                return false;
            }

            @Override
            public void release() {
            }
        };
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                20, 0.5, 0, 0, 0, 0, 0, 0, 0, 0,
                false, MilitaryRestrictions.DATA_POLICY_WARN,
                List.of(), 1, Integer.MAX_VALUE, true);
        OffRoader offRoader = new OffRoader(steepTerrain);
        offRoader.setMilitaryRestrictions(restrictions);

        GHRequest request = new GHRequest(List.of(
                new GHPoint(25.00, 121.00),
                new GHPoint(25.01, 121.01)));
        request.putHint("grid_interval", 100);
        request.putHint("max_slope", 60);
        request.putHint("max_cells", 10_000);
        request.putHint("timeout_ms", 10_000);
        OffRoadResponse response = offRoader.offroad(request);

        assertThat(response.getOffRoadPoints().isEmpty()).isTrue();
        assertThat(response.getBlockedSurfaceCounts()).containsKey("坡度超限");
    }

    @Test
    void shouldPreventOffroadBypassOfRestrictedRoadsByDefault() {
        RoadAccessProvider restrictedRoads = roadProviderWithRestrictedMask();
        OffRoader blocked = new OffRoader(ElevationProvider.NOOP, restrictedRoads);
        blocked.setMilitaryRestrictions(hybridRestrictions(false));
        OffRoadResponse blockedResponse = blocked.offroad(hybridRequest());

        OffRoader allowed = new OffRoader(ElevationProvider.NOOP, restrictedRoads);
        allowed.setMilitaryRestrictions(hybridRestrictions(true));
        OffRoadResponse allowedResponse = allowed.offroad(hybridRequest());

        assertThat(blockedResponse.getOffRoadPoints().isEmpty()).isTrue();
        assertThat(blockedResponse.getBlockedRoadCellCount()).isGreaterThan(0);
        assertThat(allowedResponse.getOffRoadPoints().isEmpty()).isFalse();
    }

    private OffRoadResponse route(double depth) {
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.5, 0, 0, 0, 0, 0, 0, 0, 0,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK,
                List.of(), 1, Integer.MAX_VALUE, false);
        OffRoader offRoader = new OffRoader(ElevationProvider.NOOP);
        offRoader.setObstacleProvider(ALL_WATER);
        offRoader.setWaterDepthProvider((lat, lon) -> depth);
        offRoader.setMilitaryRestrictions(restrictions);

        GHRequest request = new GHRequest(List.of(
                new GHPoint(25.00, 121.00),
                new GHPoint(25.01, 121.01)));
        request.putHint("grid_interval", 100);
        request.putHint("max_slope", 20);
        request.putHint("max_cells", 10_000);
        request.putHint("timeout_ms", 10_000);
        return offRoader.offroad(request);
    }

    private RoadAccessProvider roadProviderWithRestrictedMask() {
        return new RoadAccessProvider() {
            @Override
            public RoadAccess getRoad(double lat, double lon) {
                return null;
            }

            @Override
            public RoadGrid rasterizeRoads(GeoBounds bounds, int rows, int cols,
                                           double cellWidth, double cellHeight) {
                double[] speed = new double[rows * cols];
                int[] edgeIds = new int[rows * cols];
                int[] adjNodes = new int[rows * cols];
                boolean[] restricted = new boolean[rows * cols];
                java.util.Arrays.fill(edgeIds, -1);
                java.util.Arrays.fill(adjNodes, -1);
                java.util.Arrays.fill(restricted, true);
                return new RoadGrid(speed, edgeIds, adjNodes, restricted);
            }
        };
    }

    private MilitaryRestrictions hybridRestrictions(boolean allowOffroadBypass) {
        return new MilitaryRestrictions(
                30, 0.5, 0, 0, 0, 0, 0, 0, 0, 0,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK,
                List.of(), 1, Integer.MAX_VALUE, allowOffroadBypass);
    }

    private GHRequest hybridRequest() {
        GHRequest request = new GHRequest(List.of(
                new GHPoint(25.00, 121.00),
                new GHPoint(25.01, 121.01)));
        request.putHint("grid_interval", 100);
        request.putHint("max_slope", 20);
        request.putHint("max_cells", 10_000);
        request.putHint("timeout_ms", 10_000);
        request.putHint("hybrid", true);
        return request;
    }
}
