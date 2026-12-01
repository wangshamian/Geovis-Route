package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.csvreader.CsvReader;
import org.geotools.api.data.DataStore;
import org.geotools.api.data.FileDataStoreFinder;
import org.geotools.api.data.SimpleFeatureReader;
import org.geotools.api.data.SimpleFeatureSource;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.api.feature.type.AttributeDescriptor;
import org.geotools.api.filter.Filter;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.geometry.jts.JTS;
import org.geotools.geopkg.FeatureEntry;
import org.geotools.geopkg.GeoPackage;
import org.geotools.referencing.CRS;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.json.JSONArray;
import org.json.JSONObject;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.operation.valid.IsValidOp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Normalizes supported external road sources into the coordinate and tag model
 * consumed by {@link CustomRoadNetworkImporter}.
 */
public final class ExternalRoadSourceReader {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExternalRoadSourceReader.class);
    static final String ROAD_ID_TAG = "road_id";
    private static final List<String> FROM_NODE_ALIASES =
            List.of("from_node_id", "from_node", "from_id", "start_node_id", "start_node");
    private static final List<String> TO_NODE_ALIASES =
            List.of("to_node_id", "to_node", "to_id", "end_node_id", "end_node");
    private static final List<String> GEOMETRY_ALIASES =
            List.of("geometry", "geom", "wkt", "geometry_wkt");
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
    private static final List<String> NODE_ID_ALIASES =
            List.of("node_id", "id");
    private static final List<String> LONGITUDE_ALIASES =
            List.of("lon", "lng", "longitude", "x");
    private static final List<String> LATITUDE_ALIASES =
            List.of("lat", "latitude", "y");

    List<RoadFeature> read(Path file, CustomRoadNetworkProperties config) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Road source file not found: " + file.toAbsolutePath());
        }
        return switch (detectFormat(file, config.getFormat())) {
            case "geojson" -> readGeoJson(Files.readString(file, charset(config)));
            case "csv" -> readCsv(file, config);
            case "geopackage", "shapefile" -> readVector(file, config);
            default -> throw new IllegalArgumentException("Unsupported road source format: " + config.getFormat());
        };
    }

    public RoadSourceStats inspect(Path file, CustomRoadNetworkProperties config) throws IOException {
        List<RoadFeature> features = read(file, config);
        int segments = 0;
        int invalidCoordinates = 0;
        double lengthMeters = 0d;
        for (RoadFeature feature : features) {
            for (List<double[]> line : feature.getLines()) {
                for (int i = 0; i < line.size(); i++) {
                    double[] point = line.get(i);
                    if (!Double.isFinite(point[0]) || !Double.isFinite(point[1])
                            || point[0] < -90 || point[0] > 90
                            || point[1] < -180 || point[1] > 180) {
                        invalidCoordinates++;
                    }
                    if (i > 0) {
                        double[] previous = line.get(i - 1);
                        lengthMeters += com.graphhopper.util.DistanceCalcEarth.DIST_EARTH.calcDist(
                                previous[0], previous[1], point[0], point[1]);
                        segments++;
                    }
                }
            }
        }
        return new RoadSourceStats(features.size(), segments, lengthMeters, invalidCoordinates);
    }

    List<TurnRestrictionSpec> readTurnRestrictions(Path file,
                                                   CustomRoadNetworkProperties config) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Turn restriction file not found: " + file.toAbsolutePath());
        }
        CsvReader reader = new CsvReader(file.toString(), delimiter(config), charset(config));
        List<TurnRestrictionSpec> restrictions = new ArrayList<>();
        try {
            if (!reader.readHeaders()) {
                throw new IllegalArgumentException("Turn restriction CSV has no header row: " + file);
            }
            String[] headers = reader.getHeaders();
            while (reader.readRecord()) {
                Map<String, String> values = csvProperties(headers, reader);
                String from = value(values, null, List.of(
                        "from_node_id", "from_node", "from_id"));
                String via = value(values, null, List.of(
                        "via_node_id", "via_node", "via_id"));
                String to = value(values, null, List.of(
                        "to_node_id", "to_node", "to_id"));
                if (from == null || via == null || to == null) {
                    LOGGER.warn("跳过缺少 from/via/to 节点的转向限制行: {}", values);
                    continue;
                }
                restrictions.add(new TurnRestrictionSpec(from.trim(), via.trim(), to.trim(), values));
            }
        } finally {
            reader.close();
        }
        return restrictions;
    }

    List<RoadFeature> readGeoJson(String geoJson) {
        return readGeoJson(geoJson, new CustomRoadNetworkProperties());
    }

    List<RoadFeature> readGeoJson(String geoJson, CustomRoadNetworkProperties config) {
        JSONObject root = new JSONObject(geoJson);
        List<RoadFeature> features = new ArrayList<>();
        String type = root.optString("type");
        if ("FeatureCollection".equals(type)) {
            JSONArray array = root.optJSONArray("features");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    addGeoJsonFeature(array.optJSONObject(i), features, config);
                }
            }
        } else if ("Feature".equals(type)) {
            addGeoJsonFeature(root, features, config);
        } else {
            RoadFeature road = roadFeature(Collections.emptyMap(), config);
            addGeoJsonGeometry(root, Collections.emptyMap(), List.of(road), config);
            if (!road.getLines().isEmpty()) {
                features.add(road);
            }
        }
        return features;
    }

    private String detectFormat(Path file, String configuredFormat) {
        if (configuredFormat != null && !configuredFormat.isBlank()) {
            return normalizeFormat(configuredFormat);
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".geojson") || name.endsWith(".json")) {
            return "geojson";
        }
        if (name.endsWith(".gpkg")) {
            return "geopackage";
        }
        if (name.endsWith(".shp")) {
            return "shapefile";
        }
        if (name.endsWith(".csv")) {
            return "csv";
        }
        throw new IllegalArgumentException("Cannot infer road source format from file: " + file.getFileName());
    }

    private String normalizeFormat(String format) {
        return switch (format.trim().toLowerCase(Locale.ROOT)) {
            case "geojson", "json" -> "geojson";
            case "csv" -> "csv";
            case "gpkg", "geopackage" -> "geopackage";
            case "shp", "shapefile" -> "shapefile";
            default -> throw new IllegalArgumentException("Unsupported road source format: " + format);
        };
    }

    private List<RoadFeature> readVector(Path file, CustomRoadNetworkProperties config) throws IOException {
        String format = detectFormat(file, config.getFormat());
        if (format.equals("geopackage")) {
            return readGeoPackage(file, config);
        }
        DataStore store = FileDataStoreFinder.getDataStore(file.toFile());
        if (store == null) {
            throw new IOException("No GeoTools data store found for " + file.toAbsolutePath());
        }

        try {
            String typeName = selectTypeName(store, config.getLayer());
            SimpleFeatureSource source = store.getFeatureSource(typeName);
            SimpleFeatureType schema = source.getSchema();
            CoordinateReferenceSystem sourceCrs = schema.getCoordinateReferenceSystem();
            String geometryAttribute = config.getGeometryColumn();
            if (geometryAttribute == null || geometryAttribute.isBlank()) {
                geometryAttribute = schema.getGeometryDescriptor().getLocalName();
            }

            List<RoadFeature> features = new ArrayList<>();
            try (var iterator = source.getFeatures().features()) {
                while (iterator.hasNext()) {
                    addVectorFeature(iterator.next(), schema, geometryAttribute, sourceCrs, config, features);
                }
            }
            return features;
        } finally {
            store.dispose();
        }
    }

    private List<RoadFeature> readGeoPackage(Path file, CustomRoadNetworkProperties config) throws IOException {
        try (GeoPackage geopackage = new GeoPackage(file.toFile())) {
            geopackage.init();
            FeatureEntry entry = selectGeoPackageEntry(geopackage, config.getLayer());
            List<RoadFeature> features = new ArrayList<>();
            try (SimpleFeatureReader reader = geopackage.reader(entry, Filter.INCLUDE, null)) {
                SimpleFeatureType schema = reader.getFeatureType();
                String geometryAttribute = config.getGeometryColumn();
                if (geometryAttribute == null || geometryAttribute.isBlank()) {
                    geometryAttribute = entry.getGeometryColumn();
                }
                while (reader.hasNext()) {
                    addVectorFeature(reader.next(), schema, geometryAttribute,
                            schema.getCoordinateReferenceSystem(), config, features);
                }
            }
            return features;
        }
    }

    private FeatureEntry selectGeoPackageEntry(GeoPackage geopackage, String configuredLayer)
            throws IOException {
        List<FeatureEntry> features = geopackage.features();
        if (features.isEmpty()) {
            throw new IOException("GeoPackage has no feature layers");
        }
        if (configuredLayer == null || configuredLayer.isBlank()) {
            return features.get(0);
        }
        for (FeatureEntry entry : features) {
            if (entry.getTableName().equalsIgnoreCase(configuredLayer)) {
                return entry;
            }
        }
        throw new IllegalArgumentException("Layer '" + configuredLayer + "' not found. Available layers: "
                + features.stream().map(FeatureEntry::getTableName).toList());
    }

    private void addVectorFeature(SimpleFeature feature, SimpleFeatureType schema,
                                  String geometryAttribute, CoordinateReferenceSystem sourceCrs,
                                  CustomRoadNetworkProperties config, List<RoadFeature> features)
            throws IOException {
        Object geometryValue = feature.getAttribute(geometryAttribute);
        if (!(geometryValue instanceof Geometry geometry)) {
            return;
        }
        Geometry transformed = transformToWgs84(geometry, sourceCrs);
        Map<String, String> properties = vectorProperties(schema, feature, geometryAttribute);
        RoadFeature road = roadFeature(properties, config);
        addJtsGeometry(transformed, road);
        if (!road.getLines().isEmpty()) {
            road.setFromCoordinate(coordinate(road.getLines().get(0), true));
            road.setToCoordinate(coordinate(road.getLines().get(road.getLines().size() - 1), false));
            features.add(road);
        }
    }

    private String selectTypeName(DataStore store, String configuredLayer) throws IOException {
        String[] names = store.getTypeNames();
        if (names.length == 0) {
            throw new IOException("Road source has no vector layers");
        }
        if (configuredLayer == null || configuredLayer.isBlank()) {
            return names[0];
        }
        for (String name : names) {
            if (name.equalsIgnoreCase(configuredLayer)) {
                return name;
            }
        }
        throw new IllegalArgumentException("Layer '" + configuredLayer + "' not found. Available layers: "
                + String.join(", ", names));
    }

    private Map<String, String> vectorProperties(SimpleFeatureType schema, SimpleFeature feature,
                                                 String geometryAttribute) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (AttributeDescriptor descriptor : schema.getAttributeDescriptors()) {
            String name = descriptor.getLocalName();
            if (name.equals(geometryAttribute)) {
                continue;
            }
            Object value = feature.getAttribute(name);
            if (value != null) {
                properties.put(name, String.valueOf(value));
            }
        }
        return properties;
    }

    private Geometry transformToWgs84(Geometry geometry, CoordinateReferenceSystem sourceCrs)
            throws IOException {
        if (geometry == null || geometry.isEmpty() || sourceCrs == null) {
            return geometry;
        }
        try {
            CoordinateReferenceSystem target = CRS.decode("EPSG:4326", true);
            if (CRS.equalsIgnoreMetadata(sourceCrs, target)) {
                return geometry;
            }
            return JTS.transform(geometry, CRS.findMathTransform(sourceCrs, target, true));
        } catch (Exception e) {
            throw new IOException("Failed to transform road source to EPSG:4326", e);
        }
    }

    private List<RoadFeature> readCsv(Path file, CustomRoadNetworkProperties config) throws IOException {
        Map<String, double[]> nodes = readCsvNodes(file, config);
        Charset csvCharset = charset(config);
        CsvReader reader = new CsvReader(file.toString(), delimiter(config), csvCharset);
        List<RoadFeature> features = new ArrayList<>();
        try {
            if (!reader.readHeaders()) {
                throw new IllegalArgumentException("CSV road source has no header row: " + file.toAbsolutePath());
            }
            String[] headers = reader.getHeaders();
            int row = 1;
            while (reader.readRecord()) {
                row++;
                Map<String, String> properties = csvProperties(headers, reader);
                RoadFeature road = roadFeature(properties, config);
                String fromId = value(properties, config.getFromNodeColumn(), FROM_NODE_ALIASES);
                String toId = value(properties, config.getToNodeColumn(), TO_NODE_ALIASES);
                road.setFromNodeId(fromId);
                road.setToNodeId(toId);
                road.setFromCoordinate(nodes.get(fromId));
                road.setToCoordinate(nodes.get(toId));

                String wkt = value(properties, config.getGeometryColumn(), GEOMETRY_ALIASES);
                if (wkt != null && !wkt.isBlank()) {
                    try {
                        Geometry geometry = new WKTReader().read(wkt);
                        addJtsGeometry(geometry, road);
                    } catch (ParseException e) {
                        LOGGER.warn("跳过无法解析的 CSV 几何: file={}, row={}, error={}",
                                file.getFileName(), row, e.getMessage());
                        continue;
                    }
                } else if (road.getFromCoordinate() != null && road.getToCoordinate() != null) {
                    road.getLines().add(List.of(road.getFromCoordinate(), road.getToCoordinate()));
                }

                if (!road.getLines().isEmpty()) {
                    if (road.getFromCoordinate() == null) {
                        road.setFromCoordinate(coordinate(road.getLines().get(0), true));
                    }
                    if (road.getToCoordinate() == null) {
                        road.setToCoordinate(coordinate(road.getLines().get(road.getLines().size() - 1), false));
                    }
                    features.add(road);
                }
            }
        } finally {
            reader.close();
        }
        return features;
    }

    private Map<String, double[]> readCsvNodes(Path edgesFile,
                                               CustomRoadNetworkProperties config) throws IOException {
        if (config.getNodesFile() == null || config.getNodesFile().isBlank()) {
            return Collections.emptyMap();
        }
        Path nodesFile = Path.of(config.getNodesFile());
        if (!nodesFile.isAbsolute()) {
            nodesFile = edgesFile.toAbsolutePath().getParent().resolve(nodesFile).normalize();
        }
        if (!Files.isRegularFile(nodesFile)) {
            throw new IllegalArgumentException("CSV node file not found: " + nodesFile);
        }

        Map<String, double[]> result = new HashMap<>();
        CsvReader reader = new CsvReader(nodesFile.toString(), delimiter(config), charset(config));
        try {
            if (!reader.readHeaders()) {
                throw new IllegalArgumentException("CSV node file has no header row: " + nodesFile);
            }
            String[] headers = reader.getHeaders();
            while (reader.readRecord()) {
                Map<String, String> values = csvProperties(headers, reader);
                String id = value(values, config.getNodeIdColumn(), NODE_ID_ALIASES);
                String lon = value(values, config.getLongitudeColumn(), LONGITUDE_ALIASES);
                String lat = value(values, config.getLatitudeColumn(), LATITUDE_ALIASES);
                if (id == null || lon == null || lat == null) {
                    continue;
                }
                result.put(id, new double[]{Double.parseDouble(lat), Double.parseDouble(lon)});
            }
        } finally {
            reader.close();
        }
        return result;
    }

    private Map<String, String> csvProperties(String[] headers, CsvReader reader) throws IOException {
        Map<String, String> properties = new LinkedHashMap<>();
        for (int i = 0; i < headers.length; i++) {
            String name = cleanHeader(headers[i]);
            String value = reader.get(i);
            if (value != null && !value.isBlank()) {
                properties.put(name, value.trim());
            }
        }
        return properties;
    }

    private RoadFeature roadFeature(Map<String, String> properties, CustomRoadNetworkProperties config) {
        Map<String, String> tags = normalizeTags(properties, config);
        RoadFeature road = new RoadFeature(tags);
        road.setFromNodeId(value(properties, config.getFromNodeColumn(), FROM_NODE_ALIASES));
        road.setToNodeId(value(properties, config.getToNodeColumn(), TO_NODE_ALIASES));
        return road;
    }

    private Map<String, String> normalizeTags(Map<String, String> properties,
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

    private String lower(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeDirection(String value) {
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

    private String normalizeAccess(String value) {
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

    private String normalizeSpeed(String value) {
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

    private void addGeoJsonFeature(JSONObject feature, List<RoadFeature> features,
                                   CustomRoadNetworkProperties config) {
        if (feature == null) {
            return;
        }
        JSONObject geometry = feature.optJSONObject("geometry");
        if (geometry == null) {
            return;
        }
        Map<String, String> properties = properties(feature.optJSONObject("properties"));
        RoadFeature road = roadFeature(properties, config);
        addGeoJsonGeometry(geometry, properties, List.of(road), config);
        if (!road.getLines().isEmpty()) {
            features.add(road);
        }
    }

    private void addGeoJsonGeometry(JSONObject geometry, Map<String, String> properties,
                                    List<RoadFeature> target, CustomRoadNetworkProperties config) {
        String type = geometry.optString("type");
        if ("LineString".equals(type)) {
            List<double[]> line = readGeoJsonLine(geometry.optJSONArray("coordinates"));
            if (line.size() > 1) {
                RoadFeature road = target.isEmpty()
                        ? roadFeature(properties, config)
                        : target.get(0);
                road.getLines().add(line);
                road.setFromCoordinate(line.get(0));
                road.setToCoordinate(line.get(line.size() - 1));
            }
        } else if ("MultiLineString".equals(type)) {
            JSONArray lines = geometry.optJSONArray("coordinates");
            if (lines != null) {
                RoadFeature road = target.isEmpty()
                        ? roadFeature(properties, config)
                        : target.get(0);
                for (int i = 0; i < lines.length(); i++) {
                    List<double[]> line = readGeoJsonLine(lines.optJSONArray(i));
                    if (line.size() > 1) {
                        road.getLines().add(line);
                    }
                }
                if (!road.getLines().isEmpty()) {
                    road.setFromCoordinate(coordinate(road.getLines().get(0), true));
                    road.setToCoordinate(coordinate(road.getLines().get(road.getLines().size() - 1), false));
                }
            }
        } else if ("GeometryCollection".equals(type)) {
            JSONArray geometries = geometry.optJSONArray("geometries");
            if (geometries != null) {
                for (int i = 0; i < geometries.length(); i++) {
                    addGeoJsonGeometry(geometries.optJSONObject(i), properties, target, config);
                }
            }
        } else {
            LOGGER.warn("Unsupported GeoJSON geometry type: {}", type);
        }
    }

    private List<double[]> readGeoJsonLine(JSONArray coordinates) {
        List<double[]> line = new ArrayList<>();
        if (coordinates == null) {
            return line;
        }
        for (int i = 0; i < coordinates.length(); i++) {
            JSONArray position = coordinates.optJSONArray(i);
            if (position == null || position.length() < 2) {
                continue;
            }
            addCoordinate(line, new double[]{position.getDouble(1), position.getDouble(0)});
        }
        return line;
    }

    private Map<String, String> properties(JSONObject properties) {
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

    private void addJtsGeometry(Geometry geometry, RoadFeature road) {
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

    private List<double[]> coordinates(LineString lineString) {
        List<double[]> line = new ArrayList<>();
        for (Coordinate coordinate : lineString.getCoordinates()) {
            if (!coordinate.isValid()) {
                continue;
            }
            addCoordinate(line, new double[]{coordinate.getY(), coordinate.getX()});
        }
        return line;
    }

    private void addCoordinate(List<double[]> line, double[] coordinate) {
        if (line.isEmpty()) {
            line.add(coordinate);
            return;
        }
        double[] previous = line.get(line.size() - 1);
        if (previous[0] != coordinate[0] || previous[1] != coordinate[1]) {
            line.add(coordinate);
        }
    }

    private double[] coordinate(List<double[]> line, boolean first) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        return first ? line.get(0) : line.get(line.size() - 1);
    }

    private String value(Map<String, String> values, String configuredName, List<String> aliases) {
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

    private char delimiter(CustomRoadNetworkProperties config) {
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

    private Charset charset(CustomRoadNetworkProperties config) {
        if (config.getCharset() == null || config.getCharset().isBlank()) {
            return StandardCharsets.UTF_8;
        }
        return Charset.forName(config.getCharset());
    }

    private String cleanHeader(String header) {
        if (header == null) {
            return "";
        }
        return header.startsWith("\uFEFF") ? header.substring(1).trim() : header.trim();
    }

    public record RoadSourceStats(int featureCount, int segmentCount,
                                  double lengthMeters, int invalidCoordinateCount) {
    }
}

final class RoadFeature {
    private final Map<String, String> tags;
    private final List<List<double[]>> lines = new ArrayList<>();
    private String fromNodeId;
    private String toNodeId;
    private double[] fromCoordinate;
    private double[] toCoordinate;

    RoadFeature(Map<String, String> tags) {
        this.tags = tags == null ? new LinkedHashMap<>() : tags;
    }

    Map<String, String> getTags() {
        return tags;
    }

    List<List<double[]>> getLines() {
        return lines;
    }

    String getFromNodeId() {
        return fromNodeId;
    }

    void setFromNodeId(String fromNodeId) {
        this.fromNodeId = fromNodeId;
    }

    String getToNodeId() {
        return toNodeId;
    }

    void setToNodeId(String toNodeId) {
        this.toNodeId = toNodeId;
    }

    double[] getFromCoordinate() {
        return fromCoordinate;
    }

    void setFromCoordinate(double[] fromCoordinate) {
        this.fromCoordinate = fromCoordinate;
    }

    double[] getToCoordinate() {
        return toCoordinate;
    }

    void setToCoordinate(double[] toCoordinate) {
        this.toCoordinate = toCoordinate;
    }
}
