package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.reader.osm.RestrictionTagParser;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.EncodedValue;
import com.graphhopper.routing.ev.MaxHeight;
import com.graphhopper.routing.ev.TurnRestriction;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.routing.util.OSMParsers;
import com.graphhopper.search.KVStorage;
import com.graphhopper.storage.BaseGraph;
import com.graphhopper.storage.RAMDirectory;
import com.graphhopper.util.EdgeExplorer;
import com.graphhopper.util.EdgeIterator;
import com.graphhopper.util.FetchMode;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CustomRoadNetworkImporterTest {

    @Test
    void shouldCreateSharedTopologyFromCsvNodeIds(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("nodes.csv"), """
                node_id,lon,lat
                A,120.1,23.1
                B,120.2,23.2
                C,120.3,23.3
                """);
        Path edges = tempDir.resolve("edges.csv");
        Files.writeString(edges, """
                from_node_id,to_node_id,wkt,road_class,direction,speed_kph,access
                A,B,"LINESTRING (120.1 23.1, 120.15 23.15, 120.2 23.2)",primary,forward,40,true
                B,C,"LINESTRING (120.3 23.3, 120.25 23.25, 120.2 23.2)",secondary,both,30,true
                """);

        EncodingManager encodingManager = mock(EncodingManager.class);
        when(encodingManager.getBytesForFlags()).thenReturn(4);
        OSMParsers osmParsers = mock(OSMParsers.class);
        when(osmParsers.acceptWay(any(ReaderWay.class))).thenReturn(true);
        GraphProcessContext processContext = mock(GraphProcessContext.class);

        BaseGraph graph = new BaseGraph.Builder(encodingManager)
                .setDir(new RAMDirectory())
                .build();
        graph.create(100);
        try {
            CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
            config.setFile(edges.toString());
            config.setNodesFile("nodes.csv");
            config.setSnapRadius(0d);

            var features = new CsvRoadSourceAdapter().read(edges, config).features();
            var topology = new RoadTopologyNormalizer().normalize(features, 1d, 1d, true);
            assertThat(topology.nodes()).hasSize(3);
            assertThat(topology.edges()).hasSize(2);

            CustomRoadNetworkImporter.ImportSummary summary =
                    new CustomRoadNetworkImporter(graph, encodingManager, osmParsers, processContext)
                            .importRoads(config);

            assertThat(summary.getNodesAdded()).isEqualTo(3);
            assertThat(summary.getEdgesAdded()).isEqualTo(2);
            assertThat(graph.getNodes()).isEqualTo(3);
            assertThat(graph.getEdges()).isEqualTo(2);

            int sharedNode = findNode(graph, 23.2, 120.2);
            EdgeExplorer explorer = graph.createEdgeExplorer();
            EdgeIterator iterator = explorer.setBaseNode(sharedNode);
            int degree = 0;
            while (iterator.next()) {
                degree++;
                assertThat(iterator.fetchWayGeometry(FetchMode.ALL).size()).isEqualTo(3);
            }
            assertThat(degree).isEqualTo(2);
            verify(processContext, org.mockito.Mockito.atLeastOnce()).processWay(
                    any(ReaderWay.class), any(), any(), any());
            verify(processContext, org.mockito.Mockito.atLeastOnce()).processEdge(
                    any(ReaderWay.class), any(), any());
        } finally {
            graph.close();
        }
    }

    @Test
    void shouldImportOsmInAddMode(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("add.osm");
        Files.writeString(osm, """
                <?xml version="1.0" encoding="UTF-8"?>
                <osm version="0.6">
                  <node id="1" lat="23.10" lon="120.10"/>
                  <node id="2" lat="23.20" lon="120.20"/>
                  <way id="10">
                    <nd ref="1"/>
                    <nd ref="2"/>
                    <tag k="highway" v="primary"/>
                  </way>
                </osm>
                """);

        TestGraph testGraph = graph();
        try {
            CustomRoadNetworkProperties config = config(osm);
            RoadSourceImportResult result =
                    new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                            testGraph.osmParsers()).importSource(config);

            assertThat(result.format()).isEqualTo("osm");
            assertThat(result.nodesAdded()).isEqualTo(2);
            assertThat(result.edgesAdded()).isEqualTo(1);
            assertThat(testGraph.graph().getEdges()).isEqualTo(1);
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldPreviewOsmOverlay(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("overlay.osm");
        Files.writeString(osm, """
                <?xml version="1.0" encoding="UTF-8"?>
                <osm version="0.6">
                  <node id="1" lat="23.10" lon="120.10"/>
                  <node id="2" lat="23.20" lon="120.20"/>
                  <way id="10">
                    <nd ref="1"/>
                    <nd ref="2"/>
                    <tag k="highway" v="primary"/>
                    <tag k="maxheight" v="3.5"/>
                  </way>
                </osm>
                """);

        TestGraph testGraph = graph();
        int from = 0;
        int to = 1;
        testGraph.graph().getNodeAccess().setNode(from, 23.10, 120.10);
        testGraph.graph().getNodeAccess().setNode(to, 23.20, 120.20);
        testGraph.graph().edge(from, to).setDistance(1000);
        try {
            CustomRoadNetworkProperties config = config(osm);
            config.setMode("overlay");
            config.setMatchTolerance(5d);

            CustomRoadNetworkImporter.OverlayPreview preview =
                    new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                            testGraph.osmParsers()).previewOverlay(config);

            assertThat(preview.getMatchedFeatures()).isEqualTo(1);
            assertThat(preview.getMatchedEdges()).isEqualTo(1);
            assertThat(preview.getUnmatchedFeatures()).isZero();
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldSplitCrossingLinesIntoFourEdges(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("crossing.geojson");
        Files.writeString(file, """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "properties": {"highway": "residential"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.10, 23.20], [120.30, 23.20]]}
                    },
                    {
                      "type": "Feature",
                      "properties": {"highway": "residential"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.20, 23.10], [120.20, 23.30]]}
                    }
                  ]
                }
                """);

        TestGraph testGraph = graph();
        try {
            CustomRoadNetworkProperties config = config(file);
            CustomRoadNetworkImporter.ImportSummary summary =
                    new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                            testGraph.osmParsers()).importRoads(config);

            assertThat(summary.getEdgesAdded()).isEqualTo(4);
            assertThat(testGraph.graph().getEdges()).isEqualTo(4);
            assertThat(testGraph.graph().getNodes()).isEqualTo(5);
            assertThat(degree(testGraph.graph(), 23.20, 120.20)).isEqualTo(4);
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldSnapNearbyEndpointsWithinTolerance(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("snap.geojson");
        Files.writeString(file, """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "properties": {"highway": "residential"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.10, 23.10], [120.20, 23.20]]}
                    },
                    {
                      "type": "Feature",
                      "properties": {"highway": "residential"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.200005, 23.200005], [120.30, 23.30]]}
                    }
                  ]
                }
                """);

        TestGraph testGraph = graph();
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setEndpointSnapTolerance(1d);
            new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                    testGraph.osmParsers()).importRoads(config);

            assertThat(testGraph.graph().getNodes()).isEqualTo(3);
            assertThat(testGraph.graph().getEdges()).isEqualTo(2);
            assertThat(degree(testGraph.graph(), 23.20, 120.20)).isEqualTo(2);
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldNotConnectBridgeCrossingToGroundRoad(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("bridge.geojson");
        Files.writeString(file, """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "properties": {"highway": "primary", "bridge": "yes", "layer": "1"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.10, 23.20], [120.30, 23.20]]}
                    },
                    {
                      "type": "Feature",
                      "properties": {"highway": "residential", "layer": "0"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.20, 23.10], [120.20, 23.30]]}
                    }
                  ]
                }
                """);

        TestGraph testGraph = graph();
        try {
            CustomRoadNetworkProperties config = config(file);
            new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                    testGraph.osmParsers()).importRoads(config);

            assertThat(testGraph.graph().getNodes()).isEqualTo(4);
            assertThat(testGraph.graph().getEdges()).isEqualTo(2);
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldApplyTurnRestrictionCsv(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("roads.geojson");
        Files.writeString(file, """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "properties": {"highway": "primary", "from_node_id": "A", "to_node_id": "B"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.10, 23.10], [120.20, 23.20]]}
                    },
                    {
                      "type": "Feature",
                      "properties": {"highway": "primary", "from_node_id": "B", "to_node_id": "C"},
                      "geometry": {"type": "LineString",
                        "coordinates": [[120.20, 23.20], [120.30, 23.10]]}
                    }
                  ]
                }
                """);
        Files.writeString(tempDir.resolve("turn-restrictions.csv"), """
                from_node_id,via_node_id,to_node_id,restriction
                A,B,C,no_right_turn
                """);

        BooleanEncodedValue restrictionEncodedValue = TurnRestriction.create("test");
        restrictionEncodedValue.init(new EncodedValue.InitializerConfig());
        OSMParsers osmParsers = mock(OSMParsers.class);
        when(osmParsers.acceptWay(any(ReaderWay.class))).thenReturn(true);
        when(osmParsers.getRestrictionTagParsers()).thenReturn(List.of(
                new RestrictionTagParser(List.of("motorcar"), restrictionEncodedValue)));
        EncodingManager encodingManager = mock(EncodingManager.class);
        when(encodingManager.getBytesForFlags()).thenReturn(4);
        BaseGraph graph = new BaseGraph.Builder(encodingManager)
                .setDir(new RAMDirectory())
                .withTurnCosts(true)
                .build();
        graph.create(100);
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setTurnRestrictionsFile("turn-restrictions.csv");
            new CustomRoadNetworkImporter(graph, encodingManager, osmParsers).importRoads(config);

            int a = findNode(graph, 23.10, 120.10);
            int b = findNode(graph, 23.20, 120.20);
            int c = findNode(graph, 23.10, 120.30);
            int ab = findEdge(graph, a, b);
            int bc = findEdge(graph, b, c);

            assertThat(graph.getTurnCostStorage().get(restrictionEncodedValue, ab, b, bc)).isTrue();
        } finally {
            graph.close();
        }
    }

    @Test
    void shouldPreferStableRoadIdOverNearbyGeometry(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("overlay.geojson");
        Files.writeString(file, """
                {
                  "type": "Feature",
                  "properties": {"road_id": "ROAD-A", "maxheight": "3.5"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.50, 23.50], [120.51, 23.51]]
                  }
                }
                """);

        TestGraph testGraph = graph();
        int from = 0;
        int to = 1;
        testGraph.graph().getNodeAccess().setNode(from, 23.10, 120.10);
        testGraph.graph().getNodeAccess().setNode(to, 23.20, 120.20);
        testGraph.graph().edge(from, to)
                .setDistance(1000)
                .setKeyValues(Map.of(
                        RoadSourceFeatureSupport.ROAD_ID_TAG,
                        new KVStorage.KValue("ROAD-A")));
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setMode("overlay");
            config.setMatchStrategy("stable_id_then_geometry");
            config.setStableIdColumn("road_id");
            config.setMatchTolerance(5d);
            config.setMinMatchCoverage(0.9);

            CustomRoadNetworkImporter.OverlayPreview preview =
                    new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                            testGraph.osmParsers()).previewOverlay(config);

            assertThat(preview.getMatchedFeatures()).isEqualTo(1);
            assertThat(preview.getMatchedEdges()).isEqualTo(1);
            assertThat(preview.getUnmatchedFeatures()).isZero();
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldReportOverlayFeaturesOutsideCoverageThreshold(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("overlay.geojson");
        Files.writeString(file, """
                {
                  "type": "Feature",
                  "properties": {"maxheight": "4.2"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.50, 23.50], [120.51, 23.51]]
                  }
                }
                """);

        TestGraph testGraph = graph();
        int from = 0;
        int to = 1;
        testGraph.graph().getNodeAccess().setNode(from, 23.10, 120.10);
        testGraph.graph().getNodeAccess().setNode(to, 23.20, 120.20);
        testGraph.graph().edge(from, to).setDistance(1000);
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setMode("overlay");
            config.setMatchStrategy("geometry");
            config.setMatchTolerance(5d);
            config.setMinMatchCoverage(0.5);

            CustomRoadNetworkImporter.OverlayPreview preview =
                    new CustomRoadNetworkImporter(testGraph.graph(), testGraph.encodingManager(),
                            testGraph.osmParsers()).previewOverlay(config);

            assertThat(preview.getMatchedFeatures()).isZero();
            assertThat(preview.getUnmatchedFeatures()).isEqualTo(1);
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldRejectUnmatchedOverlayFeatureWhenConfigured(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("overlay.geojson");
        Files.writeString(file, """
                {
                  "type": "Feature",
                  "properties": {"maxheight": "4.2"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.50, 23.50], [120.51, 23.51]]
                  }
                }
                """);

        TestGraph testGraph = graph();
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setMode("overlay");
            config.setMatchStrategy("geometry");
            config.setMatchTolerance(5d);
            config.setOnUnmatched("error");

            assertThatThrownBy(() -> new CustomRoadNetworkImporter(
                    testGraph.graph(), testGraph.encodingManager(), testGraph.osmParsers())
                    .previewOverlay(config))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("on_unmatched=error");
        } finally {
            testGraph.graph().close();
        }
    }

    @Test
    void shouldOverwriteExistingRoadByStableIdInAddMode(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("conflict-by-id.geojson");
        Files.writeString(file, """
                {
                  "type": "Feature",
                  "properties": {
                    "road_id": "ROAD-A",
                    "maxheight": "3.5"
                  },
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.50, 23.50], [120.51, 23.51]]
                  }
                }
                """);

        DecimalEncodedValue maxHeight = MaxHeight.create();
        EncodingManager encodingManager = EncodingManager.start().add(maxHeight).build();
        OSMParsers osmParsers = mock(OSMParsers.class);
        when(osmParsers.acceptWay(any(ReaderWay.class))).thenReturn(true);
        BaseGraph graph = new BaseGraph.Builder(encodingManager)
                .setDir(new RAMDirectory())
                .build();
        graph.create(100);
        graph.getNodeAccess().setNode(0, 23.10, 120.10);
        graph.getNodeAccess().setNode(1, 23.20, 120.20);
        graph.edge(0, 1)
                .setDistance(1000)
                .setKeyValues(Map.of(
                        RoadSourceFeatureSupport.ROAD_ID_TAG,
                        new KVStorage.KValue("ROAD-A")));
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setMode("add");
            config.setExistingRoadStrategy("overlay");
            config.setMatchStrategy("stable_id_then_geometry");
            config.setMatchTolerance(5d);
            config.setMinMatchCoverage(0.9);
            config.setOverlayTags(List.of("maxheight"));

            CustomRoadNetworkImporter.ImportSummary summary =
                    new CustomRoadNetworkImporter(graph, encodingManager, osmParsers)
                            .importRoads(config);

            assertThat(summary.getEdgesAdded()).isZero();
            assertThat(summary.getMatchedFeatures()).isEqualTo(1);
            assertThat(summary.getMatchedEdges()).isEqualTo(1);
            assertThat(graph.getEdges()).isEqualTo(1);
            assertThat(maxHeight.getDecimal(false, 0, graph.getEdgeAccess())).isEqualTo(3.5);
        } finally {
            graph.close();
        }
    }

    @Test
    void shouldOverwriteExistingRoadByGeometryInAddMode(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("conflict-by-geometry.geojson");
        Files.writeString(file, """
                {
                  "type": "Feature",
                  "properties": {"maxheight": "4.2"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.10, 23.10], [120.20, 23.20]]
                  }
                }
                """);

        DecimalEncodedValue maxHeight = MaxHeight.create();
        EncodingManager encodingManager = EncodingManager.start().add(maxHeight).build();
        OSMParsers osmParsers = mock(OSMParsers.class);
        when(osmParsers.acceptWay(any(ReaderWay.class))).thenReturn(true);
        BaseGraph graph = new BaseGraph.Builder(encodingManager)
                .setDir(new RAMDirectory())
                .build();
        graph.create(100);
        graph.getNodeAccess().setNode(0, 23.10, 120.10);
        graph.getNodeAccess().setNode(1, 23.20, 120.20);
        graph.edge(0, 1).setDistance(1000);
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setMode("add");
            config.setExistingRoadStrategy("overlay");
            config.setMatchStrategy("geometry");
            config.setMatchTolerance(5d);
            config.setMinMatchCoverage(0.5);
            config.setOverlayTags(List.of("maxheight"));

            CustomRoadNetworkImporter.ImportSummary summary =
                    new CustomRoadNetworkImporter(graph, encodingManager, osmParsers)
                            .importRoads(config);

            assertThat(summary.getEdgesAdded()).isZero();
            assertThat(summary.getMatchedFeatures()).isEqualTo(1);
            assertThat(summary.getMatchedEdges()).isEqualTo(1);
            assertThat(graph.getEdges()).isEqualTo(1);
            assertThat(maxHeight.getDecimal(false, 0, graph.getEdgeAccess())).isEqualTo(4.2);
        } finally {
            graph.close();
        }
    }

    @Test
    void shouldAddRoadWhenConflictUpdateFindsNoExistingRoad(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("conflict-new-road.geojson");
        Files.writeString(file, """
                {
                  "type": "Feature",
                  "properties": {"highway": "primary", "maxheight": "3.2"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.50, 23.50], [120.51, 23.51]]
                  }
                }
                """);

        DecimalEncodedValue maxHeight = MaxHeight.create();
        EncodingManager encodingManager = EncodingManager.start().add(maxHeight).build();
        OSMParsers osmParsers = mock(OSMParsers.class);
        when(osmParsers.acceptWay(any(ReaderWay.class))).thenReturn(true);
        BaseGraph graph = new BaseGraph.Builder(encodingManager)
                .setDir(new RAMDirectory())
                .build();
        graph.create(100);
        graph.getNodeAccess().setNode(0, 23.10, 120.10);
        graph.getNodeAccess().setNode(1, 23.20, 120.20);
        graph.edge(0, 1).setDistance(1000);
        try {
            CustomRoadNetworkProperties config = config(file);
            config.setMode("add");
            config.setExistingRoadStrategy("overlay");
            config.setMatchStrategy("geometry");
            config.setMatchTolerance(5d);
            config.setMinMatchCoverage(0.5);
            config.setOverlayTags(List.of("maxheight"));

            CustomRoadNetworkImporter.ImportSummary summary =
                    new CustomRoadNetworkImporter(graph, encodingManager, osmParsers)
                            .importRoads(config);

            assertThat(summary.getEdgesAdded()).isEqualTo(1);
            assertThat(summary.getMatchedFeatures()).isZero();
            assertThat(graph.getEdges()).isEqualTo(2);
        } finally {
            graph.close();
        }
    }

    private CustomRoadNetworkProperties config(Path file) {
        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setFile(file.toString());
        config.setSnapRadius(0d);
        config.setEndpointSnapTolerance(1d);
        config.setIntersectionTolerance(1d);
        config.setSplitIntersections(true);
        return config;
    }

    private TestGraph graph() {
        return graph(false);
    }

    private TestGraph graph(boolean withTurnCosts) {
        EncodingManager encodingManager = mock(EncodingManager.class);
        when(encodingManager.getBytesForFlags()).thenReturn(4);
        OSMParsers osmParsers = mock(OSMParsers.class);
        when(osmParsers.acceptWay(any(ReaderWay.class))).thenReturn(true);
        BaseGraph.Builder builder = new BaseGraph.Builder(encodingManager)
                .setDir(new RAMDirectory());
        if (withTurnCosts) {
            builder.withTurnCosts(true);
        }
        BaseGraph graph = builder.build();
        graph.create(100);
        return new TestGraph(graph, encodingManager, osmParsers);
    }

    private int degree(BaseGraph graph, double lat, double lon) {
        int node = findNode(graph, lat, lon);
        EdgeIterator iterator = graph.createEdgeExplorer().setBaseNode(node);
        int degree = 0;
        while (iterator.next()) {
            degree++;
        }
        return degree;
    }

    private int findNode(BaseGraph graph, double lat, double lon) {
        int nearest = -1;
        double nearestDistance = Double.MAX_VALUE;
        for (int node = 0; node < graph.getNodes(); node++) {
            double distance = com.graphhopper.util.DistanceCalcEarth.DIST_EARTH.calcDist(
                    lat, lon, graph.getNodeAccess().getLat(node), graph.getNodeAccess().getLon(node));
            if (distance < nearestDistance) {
                nearest = node;
                nearestDistance = distance;
            }
        }
        if (nearest >= 0 && nearestDistance <= 1d) {
            return nearest;
        }
        throw new AssertionError("Node not found: " + lat + "," + lon);
    }

    private int findEdge(BaseGraph graph, int from, int to) {
        EdgeIterator iterator = graph.createEdgeExplorer().setBaseNode(from);
        while (iterator.next()) {
            if (iterator.getAdjNode() == to) {
                return iterator.getEdge();
            }
        }
        throw new AssertionError("Edge not found: " + from + " -> " + to);
    }

    private record TestGraph(BaseGraph graph, EncodingManager encodingManager,
                             OSMParsers osmParsers) {
    }
}
