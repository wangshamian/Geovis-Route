package com.graphhopper.offroad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 从水域 manifest 和多个同网格 GeoTIFF 读取动态涉水条件。
 */
public final class GeoTiffWaterConditionProvider implements WaterConditionProvider, AutoCloseable {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final Path manifestFile;
    private final Map<String, GeoTiffLayer> layers;
    private final String source;
    private final String verticalDatum;
    private final Instant observedAt;
    private final Instant validUntil;
    private final String dataPolicy;
    private final String scenario;

    public GeoTiffWaterConditionProvider(Path manifestFile) throws IOException {
        this(manifestFile, null);
    }

    public GeoTiffWaterConditionProvider(Path manifestFile, String scenario) throws IOException {
        this.manifestFile = manifestFile.toAbsolutePath().normalize();
        this.scenario = scenario == null || scenario.isBlank() ? "normal" : scenario.trim();
        if (!"normal".equals(this.scenario)
                && !Files.isRegularFile(this.manifestFile.getParent()
                        .resolve("scenarios").resolve(this.scenario + ".json"))) {
            throw new IOException("水域场景不存在：" + this.scenario);
        }
        JsonNode manifest = OBJECT_MAPPER.readTree(Files.readString(this.manifestFile));
        JsonNode effective = applyScenario(this.manifestFile, manifest, this.scenario);
        this.source = text(effective, "source", "GeoTIFF water model");
        this.verticalDatum = text(effective, "vertical_datum", null);
        this.observedAt = instant(effective, "observed_at");
        this.validUntil = instant(effective, "valid_until");
        this.dataPolicy = text(effective, "data_policy", MilitaryRestrictions.DATA_POLICY_WARN);
        this.layers = loadLayers(
                this.manifestFile.getParent(), effective.path("layers"), this.verticalDatum);
        if (!layers.containsKey("bed_elevation") && !layers.containsKey("water_depth")) {
            throw new IOException("水域模型缺少 bed_elevation 或 water_depth 图层");
        }
        if (!layers.containsKey("water_surface") && !layers.containsKey("water_depth")) {
            throw new IOException("水域模型缺少 water_surface 或 water_depth 图层");
        }
        validateAlignment();
    }

    private JsonNode applyScenario(Path manifestPath, JsonNode manifest, String scenarioName) throws IOException {
        Path scenarioFile = manifestPath.getParent().resolve("scenarios").resolve(scenarioName + ".json");
        if (!Files.isRegularFile(scenarioFile)) {
            return manifest;
        }
        JsonNode scenarioNode = OBJECT_MAPPER.readTree(Files.readString(scenarioFile));
        com.fasterxml.jackson.databind.node.ObjectNode merged = manifest.deepCopy();
        scenarioNode.fields().forEachRemaining(entry -> {
            if ("layers".equals(entry.getKey()) && entry.getValue().isObject()) {
                com.fasterxml.jackson.databind.node.ObjectNode layerNode =
                        merged.has("layers") && merged.get("layers").isObject()
                                ? (com.fasterxml.jackson.databind.node.ObjectNode) merged.get("layers")
                                : OBJECT_MAPPER.createObjectNode();
                entry.getValue().fields().forEachRemaining(layer -> {
                    if (layerNode.has(layer.getKey()) && layerNode.get(layer.getKey()).isObject()
                            && layer.getValue().isObject()) {
                        com.fasterxml.jackson.databind.node.ObjectNode existing =
                                (com.fasterxml.jackson.databind.node.ObjectNode) layerNode.get(layer.getKey());
                        com.fasterxml.jackson.databind.node.ObjectNode override =
                                (com.fasterxml.jackson.databind.node.ObjectNode) layer.getValue();
                        if (override.hasNonNull("file") && !override.hasNonNull("sha256")) {
                            existing.remove("sha256");
                        }
                        existing.setAll(override);
                    } else {
                        layerNode.set(layer.getKey(), layer.getValue());
                    }
                });
                merged.set("layers", layerNode);
            } else {
                merged.set(entry.getKey(), entry.getValue());
            }
        });
        return merged;
    }

    private Map<String, GeoTiffLayer> loadLayers(Path base, JsonNode layerNode,
                                                 String commonVerticalDatum) throws IOException {
        if (!layerNode.isObject()) {
            throw new IOException("水域 manifest 缺少 layers");
        }
        Map<String, GeoTiffLayer> loaded = new LinkedHashMap<>();
        try {
            layerNode.fields().forEachRemaining(entry -> {
                try {
                    JsonNode config = entry.getValue();
                    String file = requiredText(config, "file");
                    Path path = base.resolve(file).normalize();
                    if (!path.startsWith(base.toAbsolutePath().normalize())) {
                        throw new IOException("图层路径越界：" + path);
                    }
                    String layerDatum = text(config, "vertical_datum", null);
                    boolean hasVerticalOffset = config.hasNonNull("vertical_offset_to_common_m");
                    if (commonVerticalDatum != null && layerDatum != null
                            && !commonVerticalDatum.equalsIgnoreCase(layerDatum)
                            && !hasVerticalOffset) {
                        throw new IOException("图层垂直基准不一致且未提供转换偏移："
                                + entry.getKey() + " / " + layerDatum
                                + " -> " + commonVerticalDatum);
                    }
                    validateHash(path, config);
                    loaded.put(entry.getKey(), new GeoTiffLayer(
                            path,
                            config.path("scale").asDouble(1.0),
                            config.path("offset").asDouble(0.0),
                            config.path("vertical_offset_to_common_m").asDouble(0.0),
                            config.hasNonNull("nodata") ? config.path("nodata").asDouble() : null));
                } catch (IOException e) {
                    throw new LayerLoadException(e);
                }
            });
        } catch (LayerLoadException e) {
            closeLayers(loaded);
            throw (IOException) e.getCause();
        }
        return loaded;
    }

    private void validateAlignment() throws IOException {
        GeoTiffLayer reference = layers.values().iterator().next();
        for (GeoTiffLayer layer : layers.values()) {
            if (!reference.hasSameGrid(layer)) {
                closeLayers(layers);
                throw new IOException("GeoTIFF 图层网格不一致：" + reference.getFile() + " / " + layer.getFile());
            }
        }
    }

    @Override
    public WaterCondition getCondition(double lat, double lon, Instant time) {
        Double bed = sample("bed_elevation", lat, lon);
        Double surface = sample("water_surface", lat, lon);
        Double directDepth = sample("water_depth", lat, lon);
        Double depth = directDepth;
        if (depth == null && bed != null && surface != null) {
            depth = Math.max(0, surface - bed);
        }
        Double flow = sample("flow_velocity", lat, lon);
        Double bearing = sample("bed_bearing", lat, lon);
        Double softness = sample("bed_softness", lat, lon);
        Double rise = sample("water_rise", lat, lon);
        Double confidence = sample("confidence", lat, lon);
        if (bed == null && surface == null && directDepth == null
                && flow == null && bearing == null && softness == null) {
            return null;
        }
        Instant requestedTime = time == null ? Instant.now() : time;
        String warning = validUntil != null && requestedTime.isAfter(validUntil)
                ? "水位或水条件已超过有效期 " + validUntil
                : null;
        return new WaterCondition(
                bed,
                surface,
                depth,
                flow,
                bearing,
                softness,
                rise,
                confidence,
                source + " [" + scenario + "]",
                verticalDatum,
                observedAt,
                validUntil,
                warning);
    }

    private Double sample(String name, double lat, double lon) {
        GeoTiffLayer layer = layers.get(name);
        return layer == null ? null : layer.sample(lat, lon);
    }

    public String getDataPolicy() {
        return dataPolicy;
    }

    public Instant getObservedAt() {
        return observedAt;
    }

    public Instant getValidUntil() {
        return validUntil;
    }

    public String getScenario() {
        return scenario;
    }

    public String getVerticalDatum() {
        return verticalDatum;
    }

    @Override
    public void close() {
        closeLayers(layers);
    }

    private void closeLayers(Map<String, GeoTiffLayer> toClose) {
        if (toClose == null) {
            return;
        }
        toClose.values().forEach(GeoTiffLayer::close);
    }

    private static String requiredText(JsonNode node, String field) throws IOException {
        if (!node.hasNonNull(field) || node.path(field).asText().isBlank()) {
            throw new IOException("缺少字段：" + field);
        }
        return node.path(field).asText();
    }

    private static String text(JsonNode node, String field, String defaultValue) {
        return node.hasNonNull(field) ? node.path(field).asText() : defaultValue;
    }

    private static Instant instant(JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            return null;
        }
        String value = node.path(field).asText();
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static void validateHash(Path path, JsonNode config) throws IOException {
        String expected = text(config, "sha256", null);
        if (expected == null || expected.isBlank()) {
            return;
        }
        String actual = sha256(path);
        if (!expected.equalsIgnoreCase(actual)) {
            throw new IOException("GeoTIFF 哈希不匹配：" + path);
        }
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[1024 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }

    private static final class LayerLoadException extends RuntimeException {
        private LayerLoadException(IOException cause) {
            super(cause);
        }
    }
}
