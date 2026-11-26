package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.graphhopper.util.DistanceCalcEarth;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.operation.distance.DistanceOp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds a routable topology from external linework. The normalizer snaps
 * endpoints, splits intersecting lines, preserves explicit node IDs and emits
 * geometry-only edges between topology nodes.
 */
final class RoadTopologyNormalizer {
    private static final Logger LOGGER = LoggerFactory.getLogger(RoadTopologyNormalizer.class);
    private static final double METERS_PER_DEGREE = 111_320d;

    NormalizedNetwork normalize(List<RoadFeature> features, double endpointTolerance,
                                double intersectionTolerance, boolean splitIntersections) {
        List<SourceLine> lines = flatten(features);
        if (lines.isEmpty()) {
            return new NormalizedNetwork(List.of(), Map.of());
        }
        List<EndpointRef> endpoints = endpoints(lines);
        Map<String, double[]> nodes = new LinkedHashMap<>();
        snapEndpoints(lines, endpoints, endpointTolerance, nodes);
        if (splitIntersections && intersectionTolerance > 0) {
            splitIntersections(lines, endpointTolerance, intersectionTolerance, nodes);
        }
        List<NormalizedEdge> edges = buildEdges(lines, nodes);
        return new NormalizedNetwork(edges, nodes);
    }

    private List<SourceLine> flatten(List<RoadFeature> features) {
        List<SourceLine> result = new ArrayList<>();
        for (RoadFeature feature : features) {
            List<List<double[]>> cleanedLines = new ArrayList<>();
            feature.getLines().forEach(line -> {
                List<double[]> cleaned = cleanLine(line);
                if (cleaned.size() > 1) {
                    cleanedLines.add(cleaned);
                }
            });
            orientLines(cleanedLines, feature);
            int lineIndex = 0;
            for (List<double[]> cleaned : cleanedLines) {
                SourceLine line = new SourceLine(feature, cleaned);
                if (lineIndex == 0) {
                    line.startNodeId = feature.getFromNodeId();
                }
                if (lineIndex == cleanedLines.size() - 1) {
                    line.endNodeId = feature.getToNodeId();
                }
                result.add(line);
                lineIndex++;
            }
        }
        return result;
    }

    private void orientLines(List<List<double[]>> lines, RoadFeature feature) {
        if (lines.isEmpty()) {
            return;
        }
        double[] first = coordinate(lines.get(0), true);
        double[] last = coordinate(lines.get(lines.size() - 1), false);
        double[] from = feature.getFromCoordinate();
        double[] to = feature.getToCoordinate();
        boolean reverse = false;
        if (from != null && to != null) {
            double firstToFrom = distance(first, from);
            double firstToTo = distance(first, to);
            reverse = firstToTo < firstToFrom;
        } else if (from != null) {
            reverse = distance(last, from) < distance(first, from);
        } else if (to != null) {
            reverse = distance(last, to) < distance(first, to);
        }
        if (reverse) {
            java.util.Collections.reverse(lines);
            lines.forEach(java.util.Collections::reverse);
        }
    }

    private List<double[]> cleanLine(List<double[]> source) {
        List<double[]> cleaned = new ArrayList<>();
        for (double[] point : source) {
            if (point == null || point.length < 2 || !Double.isFinite(point[0]) || !Double.isFinite(point[1])) {
                continue;
            }
            if (cleaned.isEmpty() || !sameCoordinate(cleaned.get(cleaned.size() - 1), point)) {
                cleaned.add(new double[]{point[0], point[1]});
            }
        }
        return cleaned;
    }

    private List<EndpointRef> endpoints(List<SourceLine> lines) {
        List<EndpointRef> endpoints = new ArrayList<>(lines.size() * 2);
        for (SourceLine line : lines) {
            sourceLineEndpoints(endpoints, line);
        }
        return endpoints;
    }

    private void sourceLineEndpoints(List<EndpointRef> endpoints, SourceLine line) {
        TopologyPoint first = line.points.get(0);
        TopologyPoint last = line.points.get(line.points.size() - 1);
        endpoints.add(new EndpointRef(endpoints.size(), line, true, line.startNodeId, first.lat, first.lon));
        endpoints.add(new EndpointRef(endpoints.size(), line, false, line.endNodeId, last.lat, last.lon));
    }

    private void snapEndpoints(List<SourceLine> lines, List<EndpointRef> endpoints,
                               double toleranceMeters, Map<String, double[]> nodes) {
        UnionFind unionFind = new UnionFind(endpoints.size());
        Map<String, List<Integer>> grid = endpointGrid(endpoints, toleranceMeters);
        for (List<Integer> cell : grid.values()) {
            for (int i = 0; i < cell.size(); i++) {
                EndpointRef first = endpoints.get(cell.get(i));
                for (int j = i + 1; j < cell.size(); j++) {
                    EndpointRef second = endpoints.get(cell.get(j));
                    if (canSnap(first, second, toleranceMeters)) {
                        unionFind.union(first.index, second.index);
                    }
                }
            }
        }
        Map<String, Integer> firstEndpointById = new HashMap<>();
        for (EndpointRef endpoint : endpoints) {
            if (endpoint.explicitId == null || endpoint.explicitId.isBlank()) {
                continue;
            }
            Integer first = firstEndpointById.putIfAbsent(endpoint.explicitId, endpoint.index);
            if (first != null) {
                unionFind.union(first, endpoint.index);
            }
        }

        Map<Integer, List<EndpointRef>> clusters = new LinkedHashMap<>();
        for (EndpointRef endpoint : endpoints) {
            clusters.computeIfAbsent(unionFind.find(endpoint.index), ignored -> new ArrayList<>()).add(endpoint);
        }
        int syntheticId = 0;
        for (List<EndpointRef> cluster : clusters.values()) {
            EndpointRef representative = representative(cluster);
            String key;
            if (representative.explicitId != null && !representative.explicitId.isBlank()) {
                key = "id:" + representative.explicitId;
            } else {
                key = "snap:" + syntheticId++;
            }
            double[] coordinate = averageCoordinate(cluster);
            nodes.put(key, coordinate);
            for (EndpointRef endpoint : cluster) {
                TopologyPoint point = endpoint.line.points.get(endpoint.start
                        ? 0 : endpoint.line.points.size() - 1);
                point.lat = coordinate[0];
                point.lon = coordinate[1];
                point.nodeKey = key;
                point.topology = true;
            }
        }
        for (SourceLine line : lines) {
            line.points.get(0).topology = true;
            line.points.get(line.points.size() - 1).topology = true;
        }
    }

    private Map<String, List<Integer>> endpointGrid(List<EndpointRef> endpoints, double toleranceMeters) {
        Map<String, List<Integer>> grid = new HashMap<>();
        double cell = cellSizeDegrees(toleranceMeters);
        for (EndpointRef endpoint : endpoints) {
            int latCell = (int) Math.floor(endpoint.lat / cell);
            int lonCell = (int) Math.floor(endpoint.lon / cell);
            for (int latOffset = -1; latOffset <= 1; latOffset++) {
                for (int lonOffset = -1; lonOffset <= 1; lonOffset++) {
                    grid.computeIfAbsent(cellKey(latCell + latOffset, lonCell + lonOffset),
                            ignored -> new ArrayList<>()).add(endpoint.index);
                }
            }
        }
        return grid;
    }

    private boolean canSnap(EndpointRef first, EndpointRef second, double toleranceMeters) {
        if (first.line == second.line && first.start == second.start) {
            return false;
        }
        if (bothExplicitDifferent(first.explicitId, second.explicitId)) {
            return false;
        }
        return DistanceCalcEarth.DIST_EARTH.calcDist(
                first.lat, first.lon, second.lat, second.lon) <= toleranceMeters;
    }

    private EndpointRef representative(List<EndpointRef> cluster) {
        for (EndpointRef endpoint : cluster) {
            if (endpoint.explicitId != null && !endpoint.explicitId.isBlank()) {
                return endpoint;
            }
        }
        return cluster.get(0);
    }

    private double[] averageCoordinate(List<EndpointRef> cluster) {
        double lat = 0;
        double lon = 0;
        for (EndpointRef endpoint : cluster) {
            lat += endpoint.lat;
            lon += endpoint.lon;
        }
        return new double[]{lat / cluster.size(), lon / cluster.size()};
    }

    private void splitIntersections(List<SourceLine> lines, double endpointTolerance,
                                    double intersectionTolerance, Map<String, double[]> nodes) {
        List<SegmentRef> segments = segments(lines);
        STRtree index = new STRtree();
        for (SegmentRef segment : segments) {
            index.insert(segment.lineString.getEnvelopeInternal(), segment);
        }
        index.build();

        Map<SourceLine, Map<Integer, List<LineInsertion>>> insertions = new IdentityHashMap<>();
        List<JunctionCluster> junctions = new ArrayList<>();
        Map<String, List<JunctionCluster>> junctionGrid = new HashMap<>();
        double cell = cellSizeDegrees(intersectionTolerance);

        for (SegmentRef first : segments) {
            @SuppressWarnings("unchecked")
            List<SegmentRef> nearby = index.query(first.lineString.getEnvelopeInternal());
            for (SegmentRef second : nearby) {
                if (second.index <= first.index
                        || second.line == first.line
                        || !canConnect(first.line, second.line)) {
                    continue;
                }
                Geometry geometry;
                try {
                    geometry = first.lineString.intersection(second.lineString);
                } catch (RuntimeException e) {
                    LOGGER.warn("跳过无效线几何的交叉计算: {}", e.getMessage());
                    continue;
                }
                if (geometry.isEmpty()) {
                    Coordinate[] nearest = DistanceOp.nearestPoints(first.lineString, second.lineString);
                    if (nearest == null || nearest.length < 2
                            || areNearlyParallel(first.lineString, second.lineString)) {
                        continue;
                    }
                    double distance = DistanceCalcEarth.DIST_EARTH.calcDist(
                            nearest[0].y, nearest[0].x, nearest[1].y, nearest[1].x);
                    if (distance > intersectionTolerance) {
                        continue;
                    }
                    double lat = (nearest[0].y + nearest[1].y) / 2;
                    double lon = (nearest[0].x + nearest[1].x) / 2;
                    JunctionCluster junction = findOrCreateJunction(
                            lat, lon, intersectionTolerance, cell, junctionGrid, junctions);
                    junction.references.add(new IntersectionRef(
                            first.line, first.segmentIndex, lat, lon));
                    junction.references.add(new IntersectionRef(
                            second.line, second.segmentIndex, lat, lon));
                    continue;
                }
                List<Coordinate> intersections = intersectionCoordinates(geometry);
                for (Coordinate coordinate : intersections) {
                    double lat = coordinate.y;
                    double lon = coordinate.x;
                    JunctionCluster junction = findOrCreateJunction(
                            lat, lon, intersectionTolerance, cell, junctionGrid, junctions);
                    junction.references.add(new IntersectionRef(
                            first.line, first.segmentIndex, lat, lon));
                    junction.references.add(new IntersectionRef(
                            second.line, second.segmentIndex, lat, lon));
                }
            }
        }

        int junctionId = 0;
        for (JunctionCluster junction : junctions) {
            String existingEndpointKey = existingEndpointKey(junction, endpointTolerance);
            String key = existingEndpointKey == null
                    ? "junction:" + junctionId++
                    : existingEndpointKey;
            boolean used = false;
            for (IntersectionRef reference : junction.references) {
                used |= addIntersectionInsertion(reference, key, endpointTolerance,
                        insertions, junction.lat, junction.lon);
            }
            if (existingEndpointKey == null && used) {
                nodes.put(key, new double[]{junction.lat, junction.lon});
            }
        }
        for (Map.Entry<SourceLine, Map<Integer, List<LineInsertion>>> entry : insertions.entrySet()) {
            rebuildLine(entry.getKey(), entry.getValue());
        }
    }

    private List<SegmentRef> segments(List<SourceLine> lines) {
        List<SegmentRef> segments = new ArrayList<>();
        for (SourceLine line : lines) {
            for (int i = 0; i < line.points.size() - 1; i++) {
                TopologyPoint start = line.points.get(i);
                TopologyPoint end = line.points.get(i + 1);
                LineString geometry = line.lineString(start, end);
                segments.add(new SegmentRef(segments.size(), line, i, geometry));
            }
        }
        return segments;
    }

    private JunctionCluster findOrCreateJunction(double lat, double lon, double toleranceMeters,
                                                  double cell, Map<String, List<JunctionCluster>> grid,
                                                  List<JunctionCluster> junctions) {
        int latCell = (int) Math.floor(lat / cell);
        int lonCell = (int) Math.floor(lon / cell);
        JunctionCluster nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (int latOffset = -1; latOffset <= 1; latOffset++) {
            for (int lonOffset = -1; lonOffset <= 1; lonOffset++) {
                for (JunctionCluster candidate : grid.getOrDefault(
                        cellKey(latCell + latOffset, lonCell + lonOffset), List.of())) {
                    double distance = DistanceCalcEarth.DIST_EARTH.calcDist(
                            lat, lon, candidate.lat, candidate.lon);
                    if (distance <= toleranceMeters && distance < nearestDistance) {
                        nearest = candidate;
                        nearestDistance = distance;
                    }
                }
            }
        }
        if (nearest != null) {
            return nearest;
        }
        JunctionCluster created = new JunctionCluster(lat, lon, new ArrayList<>());
        grid.computeIfAbsent(cellKey(latCell, lonCell), ignored -> new ArrayList<>()).add(created);
        junctions.add(created);
        return created;
    }

    private String existingEndpointKey(JunctionCluster junction, double endpointTolerance) {
        for (IntersectionRef reference : junction.references) {
            SourceLine line = reference.line;
            TopologyPoint start = line.points.get(0);
            TopologyPoint end = line.points.get(line.points.size() - 1);
            if (start.nodeKey != null && DistanceCalcEarth.DIST_EARTH.calcDist(
                    junction.lat, junction.lon, start.lat, start.lon) <= endpointTolerance) {
                return start.nodeKey;
            }
            if (end.nodeKey != null && DistanceCalcEarth.DIST_EARTH.calcDist(
                    junction.lat, junction.lon, end.lat, end.lon) <= endpointTolerance) {
                return end.nodeKey;
            }
        }
        return null;
    }

    private boolean addIntersectionInsertion(IntersectionRef reference, String nodeKey,
                                             double endpointTolerance,
                                             Map<SourceLine, Map<Integer, List<LineInsertion>>> insertions,
                                             double lat, double lon) {
        SourceLine line = reference.line;
        TopologyPoint start = line.points.get(reference.segmentIndex);
        TopologyPoint end = line.points.get(reference.segmentIndex + 1);
        if (DistanceCalcEarth.DIST_EARTH.calcDist(lat, lon, start.lat, start.lon) <= endpointTolerance) {
            start.nodeKey = start.nodeKey == null ? nodeKey : start.nodeKey;
            start.topology = true;
            return nodeKey.equals(start.nodeKey);
        }
        if (DistanceCalcEarth.DIST_EARTH.calcDist(lat, lon, end.lat, end.lon) <= endpointTolerance) {
            end.nodeKey = end.nodeKey == null ? nodeKey : end.nodeKey;
            end.topology = true;
            return nodeKey.equals(end.nodeKey);
        }
        for (TopologyPoint point : line.points) {
            if (DistanceCalcEarth.DIST_EARTH.calcDist(lat, lon, point.lat, point.lon) <= 0.05) {
                point.nodeKey = point.nodeKey == null ? nodeKey : point.nodeKey;
                point.topology = true;
                return nodeKey.equals(point.nodeKey);
            }
        }
        double fraction = fractionOnSegment(start, end, lat, lon);
        insertions.computeIfAbsent(line, ignored -> new HashMap<>())
                .computeIfAbsent(reference.segmentIndex, ignored -> new ArrayList<>())
                .add(new LineInsertion(fraction, lat, lon, nodeKey));
        return true;
    }

    private void rebuildLine(SourceLine line, Map<Integer, List<LineInsertion>> lineInsertions) {
        List<TopologyPoint> rebuilt = new ArrayList<>();
        for (int i = 0; i < line.points.size(); i++) {
            TopologyPoint point = line.points.get(i);
            rebuilt.add(point);
            List<LineInsertion> inserts = lineInsertions.get(i);
            if (inserts == null) {
                continue;
            }
            inserts.sort(Comparator.comparingDouble(insertion -> insertion.fraction));
            String previousKey = point.nodeKey;
            for (LineInsertion insertion : inserts) {
                if (insertion.nodeKey.equals(previousKey)) {
                    continue;
                }
                rebuilt.add(new TopologyPoint(insertion.lat, insertion.lon, insertion.nodeKey));
                previousKey = insertion.nodeKey;
            }
        }
        line.points = rebuilt;
    }

    private List<NormalizedEdge> buildEdges(List<SourceLine> lines, Map<String, double[]> nodes) {
        List<NormalizedEdge> edges = new ArrayList<>();
        for (SourceLine line : lines) {
            int segmentStart = 0;
            for (int i = 1; i < line.points.size(); i++) {
                TopologyPoint point = line.points.get(i);
                if (!point.topology) {
                    continue;
                }
                TopologyPoint start = line.points.get(segmentStart);
                if (start.nodeKey == null) {
                    start.nodeKey = coordinateKey(start);
                    start.topology = true;
                    nodes.putIfAbsent(start.nodeKey, new double[]{start.lat, start.lon});
                }
                if (point.nodeKey == null) {
                    point.nodeKey = coordinateKey(point);
                    nodes.putIfAbsent(point.nodeKey, new double[]{point.lat, point.lon});
                }
                if (!start.nodeKey.equals(point.nodeKey)) {
                    List<double[]> geometry = new ArrayList<>();
                    for (int j = segmentStart; j <= i; j++) {
                        geometry.add(new double[]{line.points.get(j).lat, line.points.get(j).lon});
                    }
                    edges.add(new NormalizedEdge(start.nodeKey, point.nodeKey, geometry, line.feature));
                }
                segmentStart = i;
            }
        }
        return edges;
    }

    private boolean canConnect(SourceLine first, SourceLine second) {
        if (first == second) {
            return true;
        }
        int layerFirst = layer(first.feature);
        int layerSecond = layer(second.feature);
        if (layerFirst != layerSecond) {
            return false;
        }
        boolean separatedFirst = bridgeOrTunnel(first.feature);
        boolean separatedSecond = bridgeOrTunnel(second.feature);
        return separatedFirst == separatedSecond;
    }

    private int layer(RoadFeature feature) {
        String value = feature.getTags().get("layer");
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private boolean bridgeOrTunnel(RoadFeature feature) {
        return isYes(feature.getTags().get("bridge")) || isYes(feature.getTags().get("tunnel"));
    }

    private boolean isYes(String value) {
        return value != null && List.of("yes", "true", "1").contains(value.toLowerCase(Locale.ROOT));
    }

    private List<Coordinate> intersectionCoordinates(Geometry geometry) {
        List<Coordinate> result = new ArrayList<>();
        if (geometry instanceof org.locationtech.jts.geom.Point point) {
            result.add(point.getCoordinate());
        } else {
            for (Coordinate coordinate : geometry.getCoordinates()) {
                if (coordinate.isValid()) {
                    result.add(coordinate);
                }
            }
        }
        return result;
    }

    private boolean areNearlyParallel(LineString first, LineString second) {
        Coordinate firstStart = first.getCoordinateN(0);
        Coordinate firstEnd = first.getCoordinateN(first.getNumPoints() - 1);
        Coordinate secondStart = second.getCoordinateN(0);
        Coordinate secondEnd = second.getCoordinateN(second.getNumPoints() - 1);
        double firstX = firstEnd.x - firstStart.x;
        double firstY = firstEnd.y - firstStart.y;
        double secondX = secondEnd.x - secondStart.x;
        double secondY = secondEnd.y - secondStart.y;
        double length = Math.hypot(firstX, firstY) * Math.hypot(secondX, secondY);
        if (length == 0) {
            return true;
        }
        return Math.abs((firstX * secondX + firstY * secondY) / length) >= 0.98;
    }

    private double fractionOnSegment(TopologyPoint start, TopologyPoint end, double lat, double lon) {
        double x = lon;
        double y = lat;
        double dx = end.lon - start.lon;
        double dy = end.lat - start.lat;
        double squaredLength = dx * dx + dy * dy;
        if (squaredLength == 0) {
            return 0;
        }
        double fraction = ((x - start.lon) * dx + (y - start.lat) * dy) / squaredLength;
        return Math.max(0, Math.min(1, fraction));
    }

    private double cellSizeDegrees(double toleranceMeters) {
        // Use a conservative degree cell so longitude comparisons still work at high latitudes.
        return Math.max(1e-9, toleranceMeters / (METERS_PER_DEGREE * 0.1d));
    }

    private String cellKey(int latCell, int lonCell) {
        return latCell + ":" + lonCell;
    }

    private boolean sameCoordinate(double[] first, double[] second) {
        return Math.abs(first[0] - second[0]) < 1e-9
                && Math.abs(first[1] - second[1]) < 1e-9;
    }

    private double[] coordinate(List<double[]> line, boolean first) {
        return first ? line.get(0) : line.get(line.size() - 1);
    }

    private double distance(double[] first, double[] second) {
        return DistanceCalcEarth.DIST_EARTH.calcDist(
                first[0], first[1], second[0], second[1]);
    }

    private String coordinateKey(TopologyPoint point) {
        return String.format(Locale.ROOT, "coord:%.7f:%.7f", point.lat, point.lon);
    }

    private boolean bothExplicitDifferent(String first, String second) {
        return first != null && !first.isBlank() && second != null && !second.isBlank()
                && !first.equals(second);
    }

    record NormalizedNetwork(List<NormalizedEdge> edges, Map<String, double[]> nodes) {
    }

    record NormalizedEdge(String fromNode, String toNode,
                          List<double[]> geometry, RoadFeature feature) {
    }

    private static final class SourceLine {
        private final RoadFeature feature;
        private List<TopologyPoint> points;
        private String startNodeId;
        private String endNodeId;

        private SourceLine(RoadFeature feature, List<double[]> coordinates) {
            this.feature = feature;
            this.points = new ArrayList<>();
            for (double[] coordinate : coordinates) {
                points.add(new TopologyPoint(coordinate[0], coordinate[1], null));
            }
        }

        private LineString lineString(TopologyPoint start, TopologyPoint end) {
            org.locationtech.jts.geom.GeometryFactory factory =
                    new org.locationtech.jts.geom.GeometryFactory();
            return factory.createLineString(new Coordinate[]{
                    new Coordinate(start.lon, start.lat),
                    new Coordinate(end.lon, end.lat)});
        }
    }

    private static final class TopologyPoint {
        private double lat;
        private double lon;
        private String nodeKey;
        private boolean topology;

        private TopologyPoint(double lat, double lon, String nodeKey) {
            this.lat = lat;
            this.lon = lon;
            this.nodeKey = nodeKey;
            this.topology = nodeKey != null;
        }
    }

    private static final class EndpointRef {
        private final int index;
        private final SourceLine line;
        private final boolean start;
        private final String explicitId;
        private final double lat;
        private final double lon;

        private EndpointRef(int index, SourceLine line, boolean start, String explicitId,
                            double lat, double lon) {
            this.index = index;
            this.line = line;
            this.start = start;
            this.explicitId = explicitId;
            this.lat = lat;
            this.lon = lon;
        }
    }

    private record SegmentRef(int index, SourceLine line, int segmentIndex, LineString lineString) {
    }

    private record IntersectionRef(SourceLine line, int segmentIndex, double lat, double lon) {
    }

    private record LineInsertion(double fraction, double lat, double lon, String nodeKey) {
    }

    private static final class JunctionCluster {
        private final double lat;
        private final double lon;
        private final List<IntersectionRef> references;

        private JunctionCluster(double lat, double lon, List<IntersectionRef> references) {
            this.lat = lat;
            this.lon = lon;
            this.references = references;
        }
    }

    private static final class UnionFind {
        private final int[] parent;
        private final byte[] rank;

        private UnionFind(int size) {
            parent = new int[size];
            rank = new byte[size];
            for (int i = 0; i < size; i++) {
                parent[i] = i;
            }
        }

        private int find(int value) {
            if (parent[value] != value) {
                parent[value] = find(parent[value]);
            }
            return parent[value];
        }

        private void union(int first, int second) {
            int rootFirst = find(first);
            int rootSecond = find(second);
            if (rootFirst == rootSecond) {
                return;
            }
            if (rank[rootFirst] < rank[rootSecond]) {
                parent[rootFirst] = rootSecond;
            } else if (rank[rootFirst] > rank[rootSecond]) {
                parent[rootSecond] = rootFirst;
            } else {
                parent[rootSecond] = rootFirst;
                rank[rootFirst]++;
            }
        }
    }
}
