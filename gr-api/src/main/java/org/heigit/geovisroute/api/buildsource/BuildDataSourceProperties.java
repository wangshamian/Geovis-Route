package org.heigit.geovisroute.api.buildsource;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.LinkedHashMap;
import java.util.Map;

@Getter
@Setter
public class BuildDataSourceProperties {
    private String id;
    private String name;
    private String format;
    private String file;
    private String layer;
    @JsonProperty("nodes_file")
    private String nodesFile;
    @JsonProperty("turn_restrictions_file")
    private String turnRestrictionsFile;
    private String delimiter = ",";
    private String charset = "UTF-8";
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
    private String mode = "add";
    @JsonProperty("existing_road_strategy")
    private String existingRoadStrategy = "append";
    private boolean enabled = true;
    @JsonProperty("snap_radius")
    private Double snapRadius = 25d;
    @JsonProperty("endpoint_snap_tolerance")
    private Double endpointSnapTolerance = 1d;
    @JsonProperty("intersection_tolerance")
    private Double intersectionTolerance = 1d;
    @JsonProperty("split_intersections")
    private Boolean splitIntersections = true;
    @JsonProperty("match_tolerance")
    private Double matchTolerance = 10d;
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
    private java.util.List<String> overlayTags = new java.util.ArrayList<>();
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
    private Map<String, String> tags = new LinkedHashMap<>();
    @JsonProperty("property_mapping")
    private Map<String, String> propertyMapping = new LinkedHashMap<>();
}
