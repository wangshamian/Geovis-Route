package org.heigit.geovisroute.routing.roadnetwork;

import org.heigit.geovisroute.config.profile.CustomRoadSourceProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoadNetworkStoreTest {

    @Test
    void shouldCreateReadyVersionAndCopySource(@TempDir Path tempDir) throws Exception {
        Path source = writeRoad(tempDir.resolve("roads.geojson"), 120.1, 23.1, 120.2, 23.2);
        RoadNetworkVersionRequest request = request(source, "add");

        RoadNetworkVersion version = new RoadNetworkStore(tempDir.resolve("store"))
                .createVersion("driving-hgv", request);

        assertThat(version.getStatus()).isEqualTo(RoadNetworkVersionStatus.READY);
        assertThat(version.getValidation().isValid()).isTrue();
        assertThat(version.getValidation().getFeatureCount()).isEqualTo(1);
        assertThat(version.getValidation().getSegmentCount()).isEqualTo(1);
        assertThat(version.getSources()).hasSize(1);
        assertThat(version.getSources().get(0).getSha256()).hasSize(64);
        assertThat(tempDir.resolve("store/networks/driving-hgv/versions")
                .resolve(version.getVersionId()).resolve("sources/001.geojson"))
                .exists()
                .isNotEqualTo(source);
    }

    @Test
    void shouldKeepInvalidVersionDraftAndRejectPublish(@TempDir Path tempDir) throws Exception {
        Path source = writeRoad(tempDir.resolve("invalid.geojson"), 200, 23.1, 120.2, 23.2);
        RoadNetworkStore store = new RoadNetworkStore(tempDir.resolve("store"));
        RoadNetworkVersion version = store.createVersion("invalid", request(source, "add"));

        assertThat(version.getStatus()).isEqualTo(RoadNetworkVersionStatus.DRAFT);
        assertThat(version.getValidation().isValid()).isFalse();
        assertThat(version.getValidation().getErrorCount()).isGreaterThan(0);
        assertThatThrownBy(() -> store.publishVersion("invalid", version.getVersionId(), true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未通过校验");
    }

    @Test
    void shouldPublishAndRollbackBySwitchingActiveVersion(@TempDir Path tempDir) throws Exception {
        Path source = writeRoad(tempDir.resolve("roads.geojson"), 120.1, 23.1, 120.2, 23.2);
        RoadNetworkStore store = new RoadNetworkStore(tempDir.resolve("store"));
        RoadNetworkVersion first = store.createVersion("network-a", request(source, "add"));
        RoadNetworkVersion second = store.createVersion("network-a", request(source, "add"));

        store.publishVersion("network-a", first.getVersionId(), true);
        store.publishVersion("network-a", second.getVersionId(), true);
        assertThat(store.findActiveVersion("network-a").orElseThrow().getVersionId())
                .isEqualTo(second.getVersionId());

        store.activateVersion("network-a", first.getVersionId());
        RoadNetworkVersion active = store.findActiveVersion("network-a").orElseThrow();
        assertThat(active.getVersionId()).isEqualTo(first.getVersionId());
        assertThat(active.isActive()).isTrue();
        assertThat(store.listVersions("network-a")).hasSize(2);
    }

    @Test
    void shouldPreserveUnspecifiedOverlayTagsForProfileDefaults(@TempDir Path tempDir) throws Exception {
        Path source = writeRoad(tempDir.resolve("roads.geojson"), 120.1, 23.1, 120.2, 23.2);
        RoadNetworkStore store = new RoadNetworkStore(tempDir.resolve("store"));
        RoadNetworkVersion version = store.createVersion("network-b", request(source, "overlay"));
        store.publishVersion("network-b", version.getVersionId(), true);

        List<CustomRoadSourceProperties> sources = store.resolveActiveSources("network-b");
        assertThat(sources).hasSize(1);
        assertThat(sources.get(0).getOverlayTags()).isNull();
        assertThat(sources.get(0).getTags()).isNull();
        assertThat(sources.get(0).getFile()).endsWith("001.geojson");
    }

    @Test
    void shouldPersistOverlayMatchingSettings(@TempDir Path tempDir) throws Exception {
        Path source = writeRoad(tempDir.resolve("roads.geojson"), 120.1, 23.1, 120.2, 23.2);
        CustomRoadSourceProperties sourceProperties = new CustomRoadSourceProperties();
        sourceProperties.setFile(source.toString());
        sourceProperties.setMode("overlay");
        sourceProperties.setMatchTolerance(15d);
        sourceProperties.setMatchStrategy("stable_id_then_geometry");
        sourceProperties.setStableIdColumn("road_id");
        sourceProperties.setMinMatchCoverage(0.75d);
        sourceProperties.setOnUnmatched("error");
        sourceProperties.setOnAmbiguous("best");
        sourceProperties.setMissingValuePolicy("clear");
        sourceProperties.setOverlayTags(List.of("maxheight"));

        RoadNetworkVersionRequest request = new RoadNetworkVersionRequest();
        request.setSources(List.of(sourceProperties));
        RoadNetworkStore store = new RoadNetworkStore(tempDir.resolve("store"));
        RoadNetworkVersion version = store.createVersion("overlay-settings", request);

        RoadNetworkVersion.Source saved = version.getSources().get(0);
        assertThat(saved.getMatchStrategy()).isEqualTo("stable_id_then_geometry");
        assertThat(saved.getStableIdColumn()).isEqualTo("road_id");
        assertThat(saved.getMinMatchCoverage()).isEqualTo(0.75d);
        assertThat(saved.getOnUnmatched()).isEqualTo("error");
        assertThat(saved.getOnAmbiguous()).isEqualTo("best");
        assertThat(saved.getMissingValuePolicy()).isEqualTo("clear");

        store.publishVersion("overlay-settings", version.getVersionId(), true);
        CustomRoadSourceProperties resolved = store.resolveActiveSources("overlay-settings").get(0);
        assertThat(resolved.getMatchStrategy()).isEqualTo("stable_id_then_geometry");
        assertThat(resolved.getStableIdColumn()).isEqualTo("road_id");
        assertThat(resolved.getOnAmbiguous()).isEqualTo("best");
    }

    @Test
    void shouldPersistAddConflictStrategy(@TempDir Path tempDir) throws Exception {
        Path source = writeRoad(tempDir.resolve("roads.geojson"), 120.1, 23.1, 120.2, 23.2);
        CustomRoadSourceProperties sourceProperties = new CustomRoadSourceProperties();
        sourceProperties.setFile(source.toString());
        sourceProperties.setMode("add");
        sourceProperties.setExistingRoadStrategy("overlay");
        sourceProperties.setMatchStrategy("stable_id_then_geometry");
        sourceProperties.setOverlayTags(List.of("maxheight"));

        RoadNetworkVersionRequest request = new RoadNetworkVersionRequest();
        request.setSources(List.of(sourceProperties));
        RoadNetworkStore store = new RoadNetworkStore(tempDir.resolve("store"));
        RoadNetworkVersion version = store.createVersion("add-conflict", request);

        assertThat(version.getSources().get(0).getExistingRoadStrategy()).isEqualTo("overlay");

        store.publishVersion("add-conflict", version.getVersionId(), true);
        CustomRoadSourceProperties resolved =
                store.resolveActiveSources("add-conflict").get(0);
        assertThat(resolved.getMode()).isEqualTo("add");
        assertThat(resolved.getExistingRoadStrategy()).isEqualTo("overlay");
    }

    @Test
    void shouldVersionCsvRoadSourceWithNodeSidecar(@TempDir Path tempDir) throws Exception {
        Path nodes = tempDir.resolve("nodes.csv");
        Files.writeString(nodes, """
                node_id,lon,lat
                A,120.1,23.1
                B,120.2,23.2
                C,120.3,23.3
                """);
        Path edges = tempDir.resolve("edges.csv");
        Files.writeString(edges, """
                from_node_id,to_node_id,wkt,road_class,direction,speed_kph,access,name
                A,B,"LINESTRING (120.1 23.1, 120.2 23.2)",primary,forward,40,true,Main Road
                B,C,"LINESTRING (120.2 23.2, 120.3 23.3)",secondary,both,30,true,Side Road
                """);
        Files.writeString(tempDir.resolve("turn-restrictions.csv"), """
                from_node_id,via_node_id,to_node_id,restriction
                A,B,C,no_right_turn
                """);
        CustomRoadSourceProperties sourceProperties = new CustomRoadSourceProperties();
        sourceProperties.setFile(edges.toString());
        sourceProperties.setNodesFile("nodes.csv");
        sourceProperties.setTurnRestrictionsFile("turn-restrictions.csv");

        RoadNetworkVersionRequest request = new RoadNetworkVersionRequest();
        request.setSources(List.of(sourceProperties));
        RoadNetworkVersion version = new RoadNetworkStore(tempDir.resolve("store"))
                .createVersion("csv-network", request);

        assertThat(version.getStatus()).isEqualTo(RoadNetworkVersionStatus.READY);
        assertThat(version.getValidation().getFeatureCount()).isEqualTo(2);
        assertThat(version.getValidation().getSegmentCount()).isEqualTo(2);
        assertThat(version.getSources()).hasSize(1);
        assertThat(version.getSources().get(0).getReaderOptions())
                .containsEntry("nodes_file", "001-nodes.csv")
                .containsEntry("turn_restrictions_file", "001-turn-restrictions.csv");
        assertThat(tempDir.resolve("store/networks/csv-network/versions")
                .resolve(version.getVersionId()).resolve("sources/001-nodes.csv"))
                .exists();
        assertThat(tempDir.resolve("store/networks/csv-network/versions")
                .resolve(version.getVersionId()).resolve("sources/001-turn-restrictions.csv"))
                .exists();
    }

    @Test
    void shouldVersionOsmSourceThroughUnifiedValidation(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("roads.osm");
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

        RoadNetworkVersion version = new RoadNetworkStore(tempDir.resolve("store"))
                .createVersion("osm-network", request(osm, "overlay"));

        assertThat(version.getStatus()).isEqualTo(RoadNetworkVersionStatus.READY);
        assertThat(version.getValidation().isValid()).isTrue();
        assertThat(version.getValidation().getFeatureCount()).isEqualTo(1);
        assertThat(version.getValidation().getSegmentCount()).isEqualTo(1);
    }

    private RoadNetworkVersionRequest request(Path source, String mode) {
        CustomRoadSourceProperties sourceProperties = new CustomRoadSourceProperties();
        sourceProperties.setFile(source.toString());
        sourceProperties.setMode(mode);
        sourceProperties.setSnapRadius(25d);
        sourceProperties.setMatchTolerance(10d);

        RoadNetworkVersionRequest request = new RoadNetworkVersionRequest();
        request.setDescription("test version");
        request.setSources(List.of(sourceProperties));
        return request;
    }

    private Path writeRoad(Path file, double startLon, double startLat,
                           double endLon, double endLat) throws Exception {
        String geoJson = """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "properties": {"name": "test road", "maxheight": "3.5"},
                      "geometry": {
                        "type": "LineString",
                        "coordinates": [
                          [%s, %s],
                          [%s, %s]
                        ]
                      }
                    }
                  ]
                }
                """.formatted(startLon, startLat, endLon, endLat);
        Files.writeString(file, geoJson);
        return file;
    }
}
