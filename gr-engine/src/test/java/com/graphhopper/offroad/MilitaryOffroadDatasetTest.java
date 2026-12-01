package com.graphhopper.offroad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MilitaryOffroadDatasetTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void shouldContainAllRequiredFactorsAndSources() throws Exception {
        JsonNode manifest = readJson("manifest.json");
        Set<String> factors = new HashSet<>();
        for (JsonNode factor : manifest.path("factors")) {
            factors.add(factor.path("factor").asText());
            assertThat(factor.path("files")).isNotEmpty();
        }

        assertThat(factors).contains(
                "elevation_and_slope",
                "surface_type",
                "water_depth",
                "road_military_and_facility_restrictions",
                "ground_bearing",
                "lateral_slope",
                "obstacle_clearance",
                "mission_zones_and_checkpoints",
                "dynamic_water_conditions");
        assertThat(manifest.path("sources")).hasSizeGreaterThanOrEqualTo(5);
        assertThat(manifest.path("osm_coverage").path("bridge").asInt()).isGreaterThan(0);
        assertThat(manifest.path("osm_coverage").path("maxheight").asInt()).isGreaterThan(0);
    }

    @Test
    void shouldProvideRealOsmExtractAndControlledScenarios() throws Exception {
        JsonNode osm = readJson("osm/military-road-restrictions.geojson");
        JsonNode scenarios = readJson("scenarios/scenarios.json");

        assertThat(osm.path("features").size()).isGreaterThan(500);
        assertThat(scenarios.path("cases").size()).isGreaterThanOrEqualTo(6);
        assertThat(scenarios.path("cases").toString()).contains(
                "/offroad", "/hybrid", "military-wheeled", "military-tracked", "military-logistics");
    }

    @Test
    void shouldProvideReadableSyntheticRasters() throws Exception {
        JsonNode metadata = readJson("synthetic/synthetic_metadata.json");
        assertThat(metadata.path("synthetic").asBoolean()).isTrue();

        for (String layer : new String[]{
                "inland_water_depth", "lateral_slope", "ground_bearing", "obstacle_clearance"}) {
            JsonNode layerMetadata = metadata.path("layers").path(layer);
            assertThat(layerMetadata.path("scale").asDouble()).isPositive();
            Path imagePath = datasetRoot().resolve("synthetic").resolve(layerMetadata.path("file").asText());
            assertThat(imagePath).exists();
            try (InputStream input = Files.newInputStream(imagePath)) {
                var image = ImageIO.read(input);
                assertThat(image).isNotNull();
                assertThat(image.getWidth()).isEqualTo(200);
                assertThat(image.getHeight()).isEqualTo(200);
            }
        }
        JsonNode catalog = readJson("preview/layer_catalog.json");
        assertThat(catalog.path("bbox").get(0).asDouble()).isLessThanOrEqualTo(118.15);
        assertThat(catalog.path("bbox").get(2).asDouble()).isGreaterThanOrEqualTo(122.1);
        assertThat(catalog.path("layers").toString()).contains(
                "dynamic-taiwan-bed-elevation",
                "dynamic-taiwan-water-depth-normal",
                "dynamic-taiwan-flow-high",
                "dynamic-taiwan-bearing-soft")
                .doesNotContain("taipei-military-test")
                .doesNotContain("开源派生地形")
                .doesNotContain("osm-restrictions");
    }

    @Test
    void shouldProvideScenarioVariantPreviewsForWaterFields() {
        Path previewRoot = datasetRoot().resolve("water/taiwan-dynamic-water/preview");
        for (String file : new String[]{
                "bed-elevation.png",
                "water-depth-normal.png",
                "water-depth-flood.png",
                "water-depth-rising.png",
                "flow-normal.png",
                "flow-high.png",
                "bearing-normal.png",
                "bearing-soft.png",
                "softness-normal.png",
                "softness-soft.png",
                "water-rise.png"}) {
            Path preview = previewRoot.resolve(file);
            assertThat(preview).exists();
            assertThat(preview).isNotEmptyFile();
        }
    }

    @Test
    void shouldProvideDerivedTerrainRasters() {
        for (String file : new String[]{
                "elevation_srtm_m.tif",
                "slope_deg.tif",
                "gradient_east_deg.tif",
                "gradient_north_deg.tif"}) {
            Path path = datasetRoot().resolve("terrain").resolve(file);
            assertThat(path).exists();
            assertThat(path).isNotEmptyFile();
        }
    }

    @Test
    void shouldLoadSyntheticInlandWaterWithExistingProvider() throws Exception {
        Path synthetic = datasetRoot().resolve("synthetic");
        RasterWaterDepthProvider provider = new RasterWaterDepthProvider(
                synthetic.resolve("inland_water_depth.png"),
                synthetic.resolve("inland_water_depth.json"));
        JsonNode metadata = readJson("synthetic/inland_water_depth.json");
        JsonNode bbox = metadata.path("bbox");
        int width = metadata.path("width").asInt();
        int height = metadata.path("height").asInt();

        double min = Double.MAX_VALUE;
        double max = 0;
        for (int row = 0; row < height; row += 5) {
            for (int col = 0; col < width; col += 5) {
                double lon = bbox.get(0).asDouble()
                        + (col + 0.5) / width * (bbox.get(2).asDouble() - bbox.get(0).asDouble());
                double lat = bbox.get(3).asDouble()
                        - (row + 0.5) / height * (bbox.get(3).asDouble() - bbox.get(1).asDouble());
                Double depth = provider.getWaterDepth(lat, lon);
                if (depth != null) {
                    min = Math.min(min, depth);
                    max = Math.max(max, depth);
                }
            }
        }

        assertThat(min).isLessThan(1.0);
        assertThat(max).isGreaterThan(1.5);
    }

    @Test
    void shouldMatchManifestFileHashes() throws Exception {
        JsonNode files = readJson("manifest.json").path("files");
        var entries = files.fields();
        while (entries.hasNext()) {
            var entry = entries.next();
            Path path = datasetRoot().resolve(entry.getKey());
            JsonNode expected = entry.getValue();
            assertThat(path).exists();
            assertThat(path).hasSize(expected.path("bytes").asLong());
            assertThat(sha256(path)).isEqualTo(expected.path("sha256").asText());
        }
    }

    private String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private JsonNode readJson(String relativePath) throws Exception {
        return OBJECT_MAPPER.readTree(datasetRoot().resolve(relativePath).toFile());
    }

    private Path datasetRoot() {
        Path inRepository = Path.of("data/military-offroad");
        return Files.exists(inRepository) ? inRepository : Path.of("../data/military-offroad");
    }
}
