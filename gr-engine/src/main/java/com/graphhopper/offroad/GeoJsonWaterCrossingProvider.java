package com.graphhopper.offroad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.geotools.geojson.geom.GeometryJSON;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.index.strtree.STRtree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 从 GeoJSON 加载涉水设施。
 */
public final class GeoJsonWaterCrossingProvider implements WaterCrossingProvider {
    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final STRtree index = new STRtree();
    private final Map<Geometry, WaterCrossing> influenceAreas = new LinkedHashMap<>();
    private final double searchRadiusMeters;

    public GeoJsonWaterCrossingProvider(Path file) throws IOException {
        this(file, 25);
    }

    public GeoJsonWaterCrossingProvider(Path file, double searchRadiusMeters) throws IOException {
        this.searchRadiusMeters = Math.max(1, searchRadiusMeters);
        JsonNode root = OBJECT_MAPPER.readTree(Files.readString(file));
        JsonNode features = root.path("features");
        if (!features.isArray()) {
            throw new IOException("涉水要素文件缺少 FeatureCollection.features：" + file);
        }
        for (JsonNode feature : features) {
            JsonNode geometryNode = feature.path("geometry");
            if (geometryNode.isMissingNode() || geometryNode.isNull()) {
                continue;
            }
            try {
                Geometry geometry = new GeometryJSON(9).read(geometryNode.toString());
                if (geometry == null || geometry.isEmpty()) {
                    continue;
                }
                JsonNode properties = feature.path("properties");
                double clearWidth = number(properties, "clear_width_m", 0.0);
                double influenceMeters = Math.max(searchRadiusMeters, clearWidth / 2 + 2);
                Geometry influence = geometry.buffer(influenceMeters / 111_320.0);
                WaterCrossing crossing = toCrossing(properties, geometry);
                influenceAreas.put(influence, crossing);
                index.insert(influence.getEnvelopeInternal(), influence);
            } catch (Exception e) {
                throw new IOException("涉水要素解析失败：" + e.getMessage(), e);
            }
        }
        index.build();
    }

    @Override
    public WaterCrossing findCrossing(double lat, double lon) {
        Point point = GEOMETRY_FACTORY.createPoint(new Coordinate(lon, lat));
        @SuppressWarnings("unchecked")
        java.util.List<Geometry> candidates = index.query(point.getEnvelopeInternal());
        for (Geometry influence : candidates) {
            if (influence.covers(point)) {
                return influenceAreas.get(influence);
            }
        }
        return null;
    }

    private WaterCrossing toCrossing(JsonNode properties, Geometry geometry) {
        Map<String, String> attributes = new LinkedHashMap<>();
        properties.fields().forEachRemaining(entry ->
                attributes.put(entry.getKey(), entry.getValue().asText()));
        return new WaterCrossing(
                text(properties, "id", "water-crossing-" + geometry.hashCode()),
                text(properties, "crossing_type", "ford"),
                geometry,
                number(properties, "length_m", null),
                number(properties, "clear_width_m", null),
                number(properties, "clear_height_m", null),
                number(properties, "max_bridge_load_t", null),
                number(properties, "depth_m", null),
                number(properties, "flow_mps", null),
                number(properties, "bed_bearing_kpa", null),
                number(properties, "softness", null),
                number(properties, "entry_slope_deg", null),
                number(properties, "exit_slope_deg", null),
                number(properties, "water_rise_m_per_h", null),
                text(properties, "source", null),
                instant(properties, "observed_at"),
                instant(properties, "valid_until"),
                attributes);
    }

    private static String text(JsonNode node, String field, String defaultValue) {
        return node.hasNonNull(field) ? node.path(field).asText() : defaultValue;
    }

    private static Double number(JsonNode node, String field, Double defaultValue) {
        if (!node.hasNonNull(field) || !node.path(field).isNumber()) {
            return defaultValue;
        }
        return node.path(field).asDouble();
    }

    private static Instant instant(JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            return null;
        }
        try {
            return Instant.parse(node.path(field).asText());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
