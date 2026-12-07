package org.heigit.geovisroute.config.profile;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/**
 * 建图阶段使用的一个路网输入源。
 * <p>
 * 支持 OSM、GeoPackage、Shapefile、GeoJSON 和 CSV。所有格式都会先转换为统一的
 * 路网来源对象，并统一支持 add 与 overlay。
 */
@Getter
@Setter
public class CustomRoadSourceProperties {
    @JsonProperty("file")
    private String file;

    @JsonProperty("format")
    private String format;

    @JsonProperty("layer")
    private String layer;

    @JsonProperty("nodes_file")
    private String nodesFile;

    @JsonProperty("delimiter")
    private String delimiter;

    @JsonProperty("charset")
    private String charset;

    @JsonProperty("from_node_column")
    private String fromNodeColumn;

    @JsonProperty("to_node_column")
    private String toNodeColumn;

    @JsonProperty("geometry_column")
    private String geometryColumn;

    @JsonProperty("node_id_column")
    private String nodeIdColumn;

    @JsonProperty("longitude_column")
    private String longitudeColumn;

    @JsonProperty("latitude_column")
    private String latitudeColumn;

    @JsonProperty("road_class_column")
    private String roadClassColumn;

    @JsonProperty("speed_column")
    private String speedColumn;

    @JsonProperty("direction_column")
    private String directionColumn;

    @JsonProperty("access_column")
    private String accessColumn;

    @JsonProperty("name_column")
    private String nameColumn;

    @JsonProperty("property_mapping")
    private Map<String, String> propertyMapping;

    @JsonProperty("mode")
    private String mode;

    @JsonProperty("existing_road_strategy")
    private String existingRoadStrategy = "append";

    @JsonProperty("snap_radius")
    private Double snapRadius;

    @JsonProperty("endpoint_snap_tolerance")
    private Double endpointSnapTolerance;

    @JsonProperty("intersection_tolerance")
    private Double intersectionTolerance;

    @JsonProperty("split_intersections")
    private Boolean splitIntersections;

    @JsonProperty("turn_restrictions_file")
    private String turnRestrictionsFile;

    @JsonProperty("match_tolerance")
    private Double matchTolerance;

    @JsonProperty("match_strategy")
    private String matchStrategy = "geometry";

    @JsonProperty("stable_id_column")
    private String stableIdColumn;

    @JsonProperty("min_match_coverage")
    private Double minMatchCoverage;

    @JsonProperty("on_unmatched")
    private String onUnmatched = "warn";

    @JsonProperty("on_ambiguous")
    private String onAmbiguous = "all";

    @JsonProperty("missing_value_policy")
    private String missingValuePolicy = "keep";

    @JsonProperty("overlay_tags")
    private List<String> overlayTags;

    @JsonProperty("tags")
    private Map<String, String> tags;
}
