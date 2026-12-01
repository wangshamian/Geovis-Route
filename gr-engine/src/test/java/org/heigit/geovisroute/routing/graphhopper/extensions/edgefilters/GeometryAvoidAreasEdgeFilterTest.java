package org.heigit.geovisroute.routing.graphhopper.extensions.edgefilters;

import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.FetchMode;
import com.graphhopper.util.PointList;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.io.WKTReader;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GeometryAvoidAreasEdgeFilterTest {

    @Test
    void shouldRejectRoadEdgeCrossingAvoidArea() throws Exception {
        Geometry avoidArea = new WKTReader().read(
                "POLYGON ((121.01 25.01, 121.03 25.01, 121.03 25.03, 121.01 25.03, 121.01 25.01))");
        GeometryAvoidAreasEdgeFilter filter = new GeometryAvoidAreasEdgeFilter(List.of(avoidArea));

        assertThat(filter.accept(edge(25.02, 121.00, 25.02, 121.04))).isFalse();
    }

    @Test
    void shouldAcceptRoadEdgeOutsideAvoidArea() throws Exception {
        Geometry avoidArea = new WKTReader().read(
                "POLYGON ((121.01 25.01, 121.03 25.01, 121.03 25.03, 121.01 25.03, 121.01 25.01))");
        GeometryAvoidAreasEdgeFilter filter = new GeometryAvoidAreasEdgeFilter(List.of(avoidArea));

        assertThat(filter.accept(edge(25.04, 121.00, 25.04, 121.04))).isTrue();
    }

    @Test
    void shouldAcceptAllEdgesWithoutAvoidAreas() {
        GeometryAvoidAreasEdgeFilter filter = new GeometryAvoidAreasEdgeFilter(List.of());

        assertThat(filter.accept(edge(25.02, 121.00, 25.02, 121.04))).isTrue();
    }

    private EdgeIteratorState edge(double startLat, double startLon, double endLat, double endLon) {
        EdgeIteratorState edge = mock(EdgeIteratorState.class);
        PointList points = new PointList();
        points.add(startLat, startLon);
        points.add(endLat, endLon);
        when(edge.fetchWayGeometry(FetchMode.ALL)).thenReturn(points);
        return edge;
    }
}
