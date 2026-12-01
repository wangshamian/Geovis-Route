package org.heigit.geovisroute.routing.roadnetwork;

import com.graphhopper.util.DistanceCalcEarth;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.heigit.geovisroute.routing.graphhopper.extensions.ExternalRoadSourceReader;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validates custom road sources before they can be published.
 */
public class RoadNetworkValidator {
    private static final Set<String> RESTRICTION_TAGS = Set.of(
            "maxheight", "maxwidth", "maxweight", "maxlength", "maxaxleload",
            "maxgradient", "maxforddepth", "maxbridgeload");
    private static final Set<String> WEIGHT_TAGS = Set.of(
            "maxweight", "maxaxleload", "maxbridgeload");

    public RoadNetworkValidationReport validate(Path versionDirectory, RoadNetworkVersion version) {
        RoadNetworkValidationReport report = new RoadNetworkValidationReport();
        report.setValidatedAt(Instant.now().toString());

        if (version.getSources() == null || version.getSources().isEmpty()) {
            report.addIssue("ERROR", "NO_SOURCES", null, "路网版本至少需要一个路网来源");
        } else {
            Set<String> checksums = new LinkedHashSet<>();
            for (RoadNetworkVersion.Source source : version.getSources()) {
                validateSource(versionDirectory, source, report, checksums);
            }
        }

        report.setValid(report.getErrorCount() == 0);
        return report;
    }

    private void validateSource(Path versionDirectory, RoadNetworkVersion.Source source,
                                RoadNetworkValidationReport report, Set<String> checksums) {
        String sourceId = source.getSourceId();
        Path file = versionDirectory.resolve(source.getStoredFile()).normalize();
        if (!file.startsWith(versionDirectory.normalize()) || !Files.isRegularFile(file)) {
            report.addIssue("ERROR", "SOURCE_NOT_FOUND", sourceId,
                    "找不到版本内保存的路网文件: " + source.getStoredFile());
            return;
        }

        String mode = source.getMode() == null
                ? "add"
                : source.getMode().trim().toLowerCase(Locale.ROOT);
        if (!"add".equals(mode) && !"overlay".equals(mode)) {
            report.addIssue("ERROR", "INVALID_MODE", sourceId,
                    "mode 只支持 add 或 overlay，当前值: " + source.getMode());
        }
        if ("add".equals(mode) && source.getSnapRadius() != null && source.getSnapRadius() < 0) {
            report.addIssue("ERROR", "INVALID_SNAP_RADIUS", sourceId, "snap_radius 不能小于 0");
        }
        if ("overlay".equals(mode) && source.getMatchTolerance() != null
                && source.getMatchTolerance() <= 0) {
            report.addIssue("ERROR", "INVALID_MATCH_TOLERANCE", sourceId,
                    "match_tolerance 必须大于 0");
        }
        validateOverlaySettings(source, report);
        validateOverlayTags(source, report);
        validateRestrictionFile(file, source, report);

        if (source.getSha256() != null && !checksums.add(source.getSha256())) {
            report.addIssue("WARNING", "DUPLICATE_SOURCE", sourceId,
                    "该来源与其他来源内容完全相同，请确认是否重复导入");
        }

        if (isGeoJson(file)) {
            validateGeoJsonSource(file, sourceId, report, source);
        } else {
            validateExternalSource(file, sourceId, report, source);
        }
    }

    private boolean isGeoJson(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".geojson") || name.endsWith(".json");
    }

    private void validateGeoJsonSource(Path file, String sourceId, RoadNetworkValidationReport report,
                                       RoadNetworkVersion.Source source) {
        try {
            JSONObject root = new JSONObject(Files.readString(file));
            SourceStats stats = new SourceStats();
            readRoot(root, sourceId, report, stats);

            source.setFeatureCount(stats.featureCount);
            source.setSegmentCount(stats.segmentCount);
            source.setLengthMeters(stats.lengthMeters);
            report.setFeatureCount(report.getFeatureCount() + stats.featureCount);
            report.setSegmentCount(report.getSegmentCount() + stats.segmentCount);
            report.setTotalLengthMeters(report.getTotalLengthMeters() + stats.lengthMeters);

            if (stats.segmentCount == 0) {
                report.addIssue("ERROR", "NO_LINE_GEOMETRY", sourceId,
                        "来源中没有可导入的 LineString 或 MultiLineString");
            }
        } catch (JSONException e) {
            report.addIssue("ERROR", "INVALID_GEOJSON", sourceId,
                    "GeoJSON 解析失败: " + e.getMessage());
        } catch (IOException e) {
            report.addIssue("ERROR", "SOURCE_READ_FAILED", sourceId,
                    "读取 GeoJSON 失败: " + e.getMessage());
        }
    }

    private void validateExternalSource(Path file, String sourceId, RoadNetworkValidationReport report,
                                        RoadNetworkVersion.Source source) {
        try {
            CustomRoadNetworkProperties config = readerConfig(file, source);
            ExternalRoadSourceReader.RoadSourceStats stats =
                    new ExternalRoadSourceReader().inspect(file, config);
            source.setFeatureCount(stats.featureCount());
            source.setSegmentCount(stats.segmentCount());
            source.setLengthMeters(stats.lengthMeters());
            report.setFeatureCount(report.getFeatureCount() + stats.featureCount());
            report.setSegmentCount(report.getSegmentCount() + stats.segmentCount());
            report.setTotalLengthMeters(report.getTotalLengthMeters() + stats.lengthMeters());

            if (stats.segmentCount() == 0) {
                report.addIssue("ERROR", "NO_LINE_GEOMETRY", sourceId,
                        "来源中没有可导入的线状几何");
            }
            if (stats.invalidCoordinateCount() > 0) {
                report.addIssue("ERROR", "INVALID_COORDINATE", sourceId,
                        "来源包含 " + stats.invalidCoordinateCount() + " 个非法经纬度坐标");
            }
        } catch (IllegalArgumentException | IOException e) {
            report.addIssue("ERROR", "SOURCE_READ_FAILED", sourceId,
                    "读取路网来源失败: " + e.getMessage());
        }
    }

    private CustomRoadNetworkProperties readerConfig(Path file, RoadNetworkVersion.Source source) {
        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setFile(file.toString());
        Map<String, Object> options = source.getReaderOptions();
        if (options == null) {
            return config;
        }
        config.setFormat(option(options, "format"));
        config.setLayer(option(options, "layer"));
        config.setNodesFile(option(options, "nodes_file"));
        config.setDelimiter(option(options, "delimiter"));
        config.setCharset(option(options, "charset"));
        config.setFromNodeColumn(option(options, "from_node_column"));
        config.setToNodeColumn(option(options, "to_node_column"));
        config.setGeometryColumn(option(options, "geometry_column"));
        config.setNodeIdColumn(option(options, "node_id_column"));
        config.setLongitudeColumn(option(options, "longitude_column"));
        config.setLatitudeColumn(option(options, "latitude_column"));
        config.setRoadClassColumn(option(options, "road_class_column"));
        config.setSpeedColumn(option(options, "speed_column"));
        config.setDirectionColumn(option(options, "direction_column"));
        config.setAccessColumn(option(options, "access_column"));
        config.setNameColumn(option(options, "name_column"));
        config.setStableIdColumn(option(options, "stable_id_column"));
        Object mapping = options.get("property_mapping");
        if (mapping instanceof Map<?, ?> map) {
            Map<String, String> propertyMapping = new java.util.LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null && value != null) {
                    propertyMapping.put(String.valueOf(key), String.valueOf(value));
                }
            });
            config.setPropertyMapping(propertyMapping);
        }
        return config;
    }

    private String option(Map<String, Object> options, String key) {
        Object value = options.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private void validateOverlayTags(RoadNetworkVersion.Source source,
                                     RoadNetworkValidationReport report) {
        List<String> tags = source.getOverlayTags();
        if (tags == null || tags.isEmpty()) {
            return;
        }
        for (String tag : tags) {
            if (tag == null || tag.isBlank()) {
                continue;
            }
            if (!RESTRICTION_TAGS.contains(tag.trim())) {
                report.addIssue("WARNING", "UNSUPPORTED_OVERLAY_TAG", source.getSourceId(),
                        "overlay_tags 中的 '" + tag + "' 当前不会被导入");
            }
        }
    }

    private void validateOverlaySettings(RoadNetworkVersion.Source source,
                                         RoadNetworkValidationReport report) {
        if (!"overlay".equalsIgnoreCase(source.getMode())) {
            return;
        }
        String strategy = source.getMatchStrategy() == null
                ? "geometry" : source.getMatchStrategy().trim().toLowerCase(Locale.ROOT);
        if (!Set.of("geometry", "stable_id_then_geometry").contains(strategy)) {
            report.addIssue("ERROR", "INVALID_MATCH_STRATEGY", source.getSourceId(),
                    "match_strategy 只支持 geometry 或 stable_id_then_geometry");
        }
        if (source.getMinMatchCoverage() != null
                && (!Double.isFinite(source.getMinMatchCoverage())
                || source.getMinMatchCoverage() < 0
                || source.getMinMatchCoverage() > 1)) {
            report.addIssue("ERROR", "INVALID_MATCH_COVERAGE", source.getSourceId(),
                    "min_match_coverage 必须在 0 到 1 之间");
        }
        if (source.getOnUnmatched() != null
                && !Set.of("warn", "error").contains(source.getOnUnmatched().trim().toLowerCase(Locale.ROOT))) {
            report.addIssue("ERROR", "INVALID_UNMATCHED_POLICY", source.getSourceId(),
                    "on_unmatched 只支持 warn 或 error");
        }
        if (source.getOnAmbiguous() != null
                && !Set.of("all", "best", "error")
                .contains(source.getOnAmbiguous().trim().toLowerCase(Locale.ROOT))) {
            report.addIssue("ERROR", "INVALID_AMBIGUOUS_POLICY", source.getSourceId(),
                    "on_ambiguous 只支持 all、best 或 error");
        }
        if (source.getMissingValuePolicy() != null
                && !Set.of("keep", "clear")
                .contains(source.getMissingValuePolicy().trim().toLowerCase(Locale.ROOT))) {
            report.addIssue("ERROR", "INVALID_MISSING_VALUE_POLICY", source.getSourceId(),
                    "missing_value_policy 只支持 keep 或 clear");
        }
    }

    private void validateRestrictionFile(Path roadFile, RoadNetworkVersion.Source source,
                                         RoadNetworkValidationReport report) {
        Map<String, Object> options = source.getReaderOptions();
        if (options == null || options.get("turn_restrictions_file") == null) {
            return;
        }
        Path restrictions = Path.of(String.valueOf(options.get("turn_restrictions_file")));
        if (!restrictions.isAbsolute()) {
            restrictions = roadFile.getParent().resolve(restrictions).normalize();
        }
        if (!Files.isRegularFile(restrictions)) {
            report.addIssue("ERROR", "TURN_RESTRICTIONS_NOT_FOUND", source.getSourceId(),
                    "找不到转向限制文件: " + restrictions);
        }
    }

    private void readRoot(JSONObject root, String sourceId,
                          RoadNetworkValidationReport report, SourceStats stats) {
        String type = root.optString("type");
        if ("FeatureCollection".equals(type)) {
            JSONArray features = root.optJSONArray("features");
            if (features == null) {
                report.addIssue("ERROR", "MISSING_FEATURES", sourceId,
                        "FeatureCollection 缺少 features 数组");
                return;
            }
            for (int i = 0; i < features.length(); i++) {
                JSONObject feature = features.optJSONObject(i);
                if (feature == null) {
                    report.addIssue("WARNING", "INVALID_FEATURE", sourceId,
                            "features[" + i + "] 不是有效对象，已忽略");
                    continue;
                }
                readFeature(feature, sourceId, report, stats);
            }
        } else if ("Feature".equals(type)) {
            readFeature(root, sourceId, report, stats);
        } else {
            stats.featureCount++;
            readGeometry(root, null, sourceId, report, stats);
        }
    }

    private void readFeature(JSONObject feature, String sourceId,
                             RoadNetworkValidationReport report, SourceStats stats) {
        JSONObject geometry = feature.optJSONObject("geometry");
        if (geometry == null) {
            report.addIssue("WARNING", "MISSING_GEOMETRY", sourceId,
                    "发现 geometry 为空的要素，已忽略");
            return;
        }
        stats.featureCount++;
        readGeometry(geometry, feature.optJSONObject("properties"), sourceId, report, stats);
    }

    private void readGeometry(JSONObject geometry, JSONObject properties, String sourceId,
                              RoadNetworkValidationReport report, SourceStats stats) {
        String type = geometry.optString("type");
        switch (type) {
            case "LineString" -> readLine(geometry.optJSONArray("coordinates"), properties,
                    sourceId, report, stats);
            case "MultiLineString" -> {
                JSONArray lines = geometry.optJSONArray("coordinates");
                if (lines == null) {
                    report.addIssue("ERROR", "MISSING_COORDINATES", sourceId,
                            "MultiLineString 缺少 coordinates");
                    return;
                }
                for (int i = 0; i < lines.length(); i++) {
                    readLine(lines.optJSONArray(i), properties, sourceId, report, stats);
                }
            }
            case "GeometryCollection" -> {
                JSONArray geometries = geometry.optJSONArray("geometries");
                if (geometries == null) {
                    report.addIssue("ERROR", "MISSING_GEOMETRIES", sourceId,
                            "GeometryCollection 缺少 geometries");
                    return;
                }
                for (int i = 0; i < geometries.length(); i++) {
                    JSONObject child = geometries.optJSONObject(i);
                    if (child != null) {
                        readGeometry(child, properties, sourceId, report, stats);
                    }
                }
            }
            default -> report.addIssue("WARNING", "UNSUPPORTED_GEOMETRY", sourceId,
                    "不支持的几何类型: " + type);
        }
    }

    private void readLine(JSONArray coordinates, JSONObject properties, String sourceId,
                          RoadNetworkValidationReport report, SourceStats stats) {
        if (coordinates == null || coordinates.length() < 2) {
            report.addIssue("ERROR", "INVALID_LINE", sourceId,
                    "LineString 至少需要两个坐标点");
            return;
        }

        double previousLat = Double.NaN;
        double previousLon = Double.NaN;
        int validPoints = 0;
        for (int i = 0; i < coordinates.length(); i++) {
            JSONArray position = coordinates.optJSONArray(i);
            if (position == null || position.length() < 2) {
                report.addIssue("ERROR", "INVALID_POSITION", sourceId,
                        "坐标点必须至少包含 [longitude, latitude]");
                continue;
            }
            double lon = position.optDouble(0, Double.NaN);
            double lat = position.optDouble(1, Double.NaN);
            if (!Double.isFinite(lon) || !Double.isFinite(lat)
                    || lon < -180 || lon > 180 || lat < -90 || lat > 90) {
                report.addIssue("ERROR", "OUT_OF_RANGE_COORDINATE", sourceId,
                        "非法坐标: [" + lon + ", " + lat + "]");
                continue;
            }
            validPoints++;
            if (Double.isFinite(previousLat)) {
                double length = DistanceCalcEarth.DIST_EARTH.calcDist(
                        previousLat, previousLon, lat, lon);
                if (length < 0.01) {
                    report.addIssue("WARNING", "ZERO_LENGTH_SEGMENT", sourceId,
                            "相邻坐标距离小于 0.01 米，导入时会被跳过");
                } else {
                    stats.segmentCount++;
                    stats.lengthMeters += length;
                }
            }
            previousLat = lat;
            previousLon = lon;
        }

        if (validPoints < 2) {
            report.addIssue("ERROR", "INSUFFICIENT_VALID_POINTS", sourceId,
                    "一条线在坐标校验后少于两个有效点");
        }
        if (properties != null) {
            validateRestrictionValues(properties, sourceId, report);
        }
    }

    private void validateRestrictionValues(JSONObject properties, String sourceId,
                                           RoadNetworkValidationReport report) {
        for (String tag : RESTRICTION_TAGS) {
            if (!properties.has(tag)) {
                continue;
            }
            String raw = String.valueOf(properties.opt(tag)).trim();
            if (raw.isBlank() || "null".equalsIgnoreCase(raw)) {
                continue;
            }
            String normalized = raw.replace(',', '.');
            if (normalized.endsWith("%")) {
                normalized = normalized.substring(0, normalized.length() - 1).trim();
            }
            try {
                double value = Double.parseDouble(normalized);
                if (!Double.isFinite(value) || value <= 0) {
                    report.addIssue("ERROR", "INVALID_RESTRICTION_VALUE", sourceId,
                            tag + " 必须大于 0，当前值: " + raw);
                }
                if (WEIGHT_TAGS.contains(tag) && value > 1000) {
                    report.addIssue("WARNING", "SUSPICIOUS_RESTRICTION_VALUE", sourceId,
                            tag + " 数值异常偏大: " + raw);
                }
            } catch (NumberFormatException e) {
                report.addIssue("ERROR", "INVALID_RESTRICTION_VALUE", sourceId,
                        tag + " 无法解析为数值: " + raw);
            }
        }
    }

    private static final class SourceStats {
        private int featureCount;
        private int segmentCount;
        private double lengthMeters;
    }
}
