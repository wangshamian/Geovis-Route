package org.heigit.geovisroute.routing.graphhopper.extensions.edgefilters;

import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.FetchMode;
import com.graphhopper.util.PointList;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;

import java.util.List;

/**
 * 拒绝与任务避让区相交的道路边，供混合路由应用 GeoJSON 避让区域。
 */
public final class GeometryAvoidAreasEdgeFilter implements EdgeFilter {

    private final List<Geometry> avoidAreas;
    private final Envelope avoidEnvelope;
    private final GeometryFactory geometryFactory = new GeometryFactory();

    public GeometryAvoidAreasEdgeFilter(List<Geometry> avoidAreas) {
        this.avoidAreas = avoidAreas == null ? List.of() : List.copyOf(avoidAreas);
        if (this.avoidAreas.isEmpty()) {
            avoidEnvelope = null;
            return;
        }
        Envelope envelope = new Envelope();
        for (Geometry area : this.avoidAreas) {
            if (area != null && !area.isEmpty()) {
                envelope.expandToInclude(area.getEnvelopeInternal());
            }
        }
        avoidEnvelope = envelope.isNull() ? null : envelope;
    }

    @Override
    public boolean accept(EdgeIteratorState edge) {
        if (avoidEnvelope == null) {
            return true;
        }
        PointList points = edge.fetchWayGeometry(FetchMode.ALL);
        if (points.size() < 2) {
            return true;
        }
        Envelope edgeEnvelope = new Envelope();
        for (int i = 0; i < points.size(); i++) {
            edgeEnvelope.expandToInclude(points.getLon(i), points.getLat(i));
        }
        if (!avoidEnvelope.intersects(edgeEnvelope)) {
            return true;
        }

        Coordinate[] coordinates = new Coordinate[points.size()];
        for (int i = 0; i < points.size(); i++) {
            coordinates[i] = new Coordinate(points.getLon(i), points.getLat(i));
        }
        LineString edgeGeometry = geometryFactory.createLineString(coordinates);
        for (Geometry area : avoidAreas) {
            if (area != null && !area.isEmpty() && area.intersects(edgeGeometry)) {
                return false;
            }
        }
        return true;
    }
}
