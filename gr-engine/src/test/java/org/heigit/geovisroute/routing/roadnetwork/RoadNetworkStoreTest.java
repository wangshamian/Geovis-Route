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
