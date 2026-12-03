package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.json.JSONObject;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.operation.valid.IsValidOp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Common feature/tag normalization shared by all format adapters.
 */
final class RoadSourceFeatureSupport {
    private static final Logger LOGGER = LoggerFactory.getLogger(RoadSourceFeatureSupport.class);

    static final String ROAD_ID_TAG = "road_id";
    static final List<String> FROM_NODE_ALIASES =
            List.of("from_node_id", "from_node", "from_id", "start_node_id", "start_node");
    static final List<String> TO_NODE_ALIASES =
            List.of("to_node_id", "to_node", "to_id", "end_node_id", "end_node");
    static final List<String> GEOMETRY_ALIASES =
            List.of("geometry", "geom", "wkt", "geometry_wkt");
    static final List<String> NODE_ID_ALIASES =
            List.of("node_id", "id");
    static final List<String> LONGITUDE_ALIASES =
            List.of("lon", "lng", "longitude", "x");
    static final List<String> LATITUDE_ALIASES =
            List.of("lat", "latitude", "y");

    private static final List<String> ROAD_CLASS_ALIASES =
            List.of("highway", "road_class", "road_type", "class", "fclass");
    private static final List<String> SPEED_ALIASES =
            List.of("maxspeed", "speed_kph", "speed", "speed_limit");
    private static final List<String> DIRECTION_ALIASES =
            List.of("oneway", "direction");
    private static final List<String> ACCESS_ALIASES =
            List.of("access", "vehicle");
    private static final List<String> CAR_ACCESS_ALIASES =
            List.of("motorcar", "car_access", "access_car");
    private static final List<String> BICYCLE_ACCESS_ALIASES =
            List.of("bicycle", "bike_access", "bicycle_access", "access_bike", "cycling_access");
    private static final List<String> FOOT_ACCESS_ALIASES =
            List.of("foot", "foot_access", "access_foot", "walking_access", "pedestrian_access");
    private static final List<String> WHEELCHAIR_ACCESS_ALIASES =
            List.of("wheelchair", "wheelchair_access", "wheelchair_accessible");
    private static final List<String> SURFACE_ALIASES =
            List.of("surface", "surface_type", "pavement", "pavement_type");
    private static final List<String> SMOOTHNESS_ALIASES =
            List.of("smoothness", "smoothness_type", "ride_quality");
    private static final List<String> TRACKTYPE_ALIASES =
            List.of("tracktype", "track_type", "track_grade");
    private static final List<String> BICYCLE_DIRECTION_ALIASES =
            List.of("oneway:bicycle", "oneway_bicycle", "bicycle_direction", "bike_direction");
    private static final List<String> FOOT_DIRECTION_ALIASES =
            List.of("oneway:foot", "oneway_foot", "foot_direction", "walking_direction");
    private static final List<String> SAC_SCALE_ALIASES =
            List.of("sac_scale", "hiking_scale", "trail_difficulty");
    private static final List<String> INCLINE_ALIASES =
            List.of("incline", "gradient");
    private static final List<String> WIDTH_ALIASES =
            List.of("width", "width_m");
    private static final List<String> KERB_ALIASES =
            List.of("kerb", "curb");
    private static final List<String> NAME_ALIASES =
            List.of("name", "road_name", "street_name");
    private static final List<String> STABLE_ID_ALIASES =
            List.of("road_id", "osm_id", "way_id", "feature_id", "source_feature_id", "id");

    private RoadSourceFeatureSupport() {
    }

    static RoadFeature roadFeature(Map<String, String> properties,
                                   CustomRoadNetworkProperties config) {
        RoadFeature road = new RoadFeature(normalizeTags(properties, config));
        road.setFromNodeId(value(properties, config.getFromNodeColumn(), FROM_NODE_ALIASES));
        road.setToNodeId(value(properties, config.getToNodeColumn(), TO_NODE_ALIASES));
        return road;
    }

    static Map<String, String> normalizeTags(Map<String, String> properties,
                                             CustomRoadNetworkProperties config) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (config.getPropertyMapping() != null) {
            config.getPropertyMapping().forEach((source, target) -> {
                String value = value(properties, source, List.of());
                if (value != null && target != null && !target.isBlank()) {
                    tags.put(target, value);
                }
            });
        }
        tags.putIfAbsent(ROAD_ID_TAG,
                value(properties, config.getStableIdColumn(), STABLE_ID_ALIASES));
        tags.putIfAbsent("highway",
                value(properties, config.getRoadClassColumn(), ROAD_CLASS_ALIASES));
        tags.putIfAbsent("maxspeed",
                normalizeSpeed(value(properties, config.getSpeedColumn(), SPEED_ALIASES)));
        tags.putIfAbsent("oneway",
                normalizeDirection(value(properties, config.getDirectionColumn(), DIRECTION_ALIASES)));
        tags.putIfAbsent("access",
                normalizeAccess(value(properties, config.getAccessColumn(), ACCESS_ALIASES)));
        tags.putIfAbsent("motorcar",
                normalizeAccess(value(properties, null, CAR_ACCESS_ALIASES)));
        tags.putIfAbsent("bicycle",
                normalizeAccess(value(properties, null, BICYCLE_ACCESS_ALIASES)));
        tags.putIfAbsent("foot",
                normalizeAccess(value(properties, null, FOOT_ACCESS_ALIASES)));
        tags.putIfAbsent("wheelchair",
                normalizeAccess(value(properties, null, WHEELCHAIR_ACCESS_ALIASES)));
        tags.putIfAbsent("surface", lower(value(properties, null, SURFACE_ALIASES)));
        tags.putIfAbsent("smoothness", lower(value(properties, null, SMOOTHNESS_ALIASES)));
        tags.putIfAbsent("tracktype", lower(value(properties, null, TRACKTYPE_ALIASES)));
        tags.putIfAbsent("sac_scale", lower(value(properties, null, SAC_SCALE_ALIASES)));
        tags.putIfAbsent("incline", value(properties, null, INCLINE_ALIASES));
        tags.putIfAbsent("width", value(properties, null, WIDTH_ALIASES));
        tags.putIfAbsent("kerb", lower(value(properties, null, KERB_ALIASES)));
        tags.putIfAbsent("oneway:bicycle",
                normalizeDirection(value(properties, null, BICYCLE_DIRECTION_ALIASES)));
        tags.putIfAbsent("oneway:foot",
                normalizeDirection(value(properties, null, FOOT_DIRECTION_ALIASES)));
        tags.putIfAbsent("name",
                value(properties, config.getNameColumn(), NAME_ALIASES));
        tags.values().removeIf(value -> value == null || value.isBlank());

        properties.forEach((key, value) -> tags.putIfAbsent(key, value));
        tags.remove("direction");
        return tags;
    }

    static void addJtsGeometry(Geometry geometry, RoadFeature road) {
        if (geometry instanceof LineString lineString) {
            List<double[]> line = coordinates(lineString);
            if (line.size() > 1) {
                road.getLines().add(line);
            }
        } else if (geometry instanceof MultiLineString multiLineString) {
            for (int i = 0; i < multiLineString.getNumGeometries(); i++) {
                addJtsGeometry(multiLineString.getGeometryN(i), road);
            }
        } else if (geometry instanceof GeometryCollection collection) {
            if (!new IsValidOp(geometry).isValid()) {
                LOGGER.warn("Road geometry is invalid but will still be imported");
            }
            for (int i = 0; i < collection.getNumGeometries(); i++) {
                addJtsGeometry(collection.getGeometryN(i), road);
            }
        }
    }

    static void addCoordinate(List<double[]> line, double[] coordinate) {
        if (line.isEmpty()) {
            line.add(coordinate);
            return;
        }
        double[] previous = line.get(line.size() - 1);
        if (previous[0] != coordinate[0] || previous[1] != coordinate[1]) {
            line.add(coordinate);
        }
    }

    static double[] coordinate(List<double[]> line, boolean first) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        return first ? line.get(0) : line.get(line.size() - 1);
    }

    static String value(Map<String, String> values, String configuredName, List<String> aliases) {
        if (configuredName != null && !configuredName.isBlank()) {
            for (Map.Entry<String, String> entry : values.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(configuredName)) {
                    return entry.getValue();
                }
            }
        }
        for (String alias : aliases) {
            for (Map.Entry<String, String> entry : values.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(alias)) {
                    return entry.getValue();
                }
            }
        }
        return null;
    }

    static Map<String, String> properties(JSONObject properties) {
        Map<String, String> values = new LinkedHashMap<>();
        if (properties == null) {
            return values;
        }
        for (String key : properties.keySet()) {
            Object value = properties.opt(key);
            if (value instanceof String || value instanceof Number || value instanceof Boolean) {
                values.put(key, String.valueOf(value));
            }
        }
        return values;
    }

    static char delimiter(CustomRoadNetworkProperties config) {
        String value = config.getDelimiter();
        if (value == null || value.isBlank()) {
            return ',';
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "\\t", "tab", "tsv" -> '\t';
            case "semicolon", ";" -> ';';
            case "pipe", "|" -> '|';
            default -> value.charAt(0);
        };
    }

    static Charset charset(CustomRoadNetworkProperties config) {
        if (config.getCharset() == null || config.getCharset().isBlank()) {
            return StandardCharsets.UTF_8;
        }
        return Charset.forName(config.getCharset());
    }

    static String cleanHeader(String header) {
        if (header == null) {
            return "";
        }
        return header.startsWith("\uFEFF") ? header.substring(1).trim() : header.trim();
    }

    private static List<double[]> coordinates(LineString lineString) {
        List<double[]> line = new ArrayList<>();
        for (Coordinate coordinate : lineString.getCoordinates()) {
            if (!coordinate.isValid()) {
                continue;
            }
            addCoordinate(line, new double[]{coordinate.getY(), coordinate.getX()});
        }
        return line;
    }

    private static String lower(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeDirection(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (List.of("b", "backward", "reverse", "-1").contains(normalized)) {
            return "-1";
        }
        if (List.of("t", "both", "bidirectional", "two_way", "two-way", "false", "0").contains(normalized)) {
            return "no";
        }
        if (List.of("f", "forward", "one_way", "one-way", "true", "1", "yes").contains(normalized)) {
            return "yes";
        }
        return normalized;
    }

    private static String normalizeAccess(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "true", "1", "y", "yes", "all", "public" -> "yes";
            case "false", "0", "n", "no", "private", "closed" -> "no";
            default -> normalized;
        };
    }

    private static String normalizeSpeed(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace(',', '.');
        if (normalized.isBlank()) {
            return null;
        }
        boolean mph = normalized.contains("mph");
        normalized = normalized.replace("km/h", "").replace("kmh", "")
                .replace("kph", "").replace("mph", "").trim();
        try {
            double speed = Double.parseDouble(normalized);
            if (mph) {
                speed *= 1.609344d;
            }
            return String.valueOf(Math.round(speed));
        } catch (NumberFormatException ignored) {
            return value.trim();
        }
    }
}
