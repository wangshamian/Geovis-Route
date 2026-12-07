package org.heigit.geovisroute.routing.roadnetwork;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent manifest of one immutable custom road network source version.
 */
@Getter
@Setter
public class RoadNetworkVersion {
    @JsonProperty("network_id")
    private String networkId;
    @JsonProperty("version_id")
    private String versionId;
    private String description;
    private RoadNetworkVersionStatus status = RoadNetworkVersionStatus.DRAFT;
    @JsonProperty("created_at")
    private String createdAt;
    @JsonProperty("validated_at")
    private String validatedAt;
    @JsonProperty("published_at")
    private String publishedAt;
    private boolean active;
    @JsonProperty("requires_graph_rebuild")
    private boolean requiresGraphRebuild;
    @JsonProperty("manifest_sha256")
    private String manifestSha256;
    private List<Source> sources = new ArrayList<>();
    private RoadNetworkValidationReport validation;

    @Getter
    @Setter
    public static class Source {
        @JsonProperty("source_id")
        private String sourceId;
        @JsonProperty("original_file")
        private String originalFile;
        @JsonProperty("stored_file")
        private String storedFile;
        private String sha256;
        @JsonProperty("size_bytes")
        private long sizeBytes;
        private String mode;
        @JsonProperty("existing_road_strategy")
        private String existingRoadStrategy;
        @JsonProperty("snap_radius")
        private Double snapRadius;
        @JsonProperty("match_tolerance")
        private Double matchTolerance;
        @JsonProperty("match_strategy")
        private String matchStrategy;
        @JsonProperty("stable_id_column")
        private String stableIdColumn;
        @JsonProperty("min_match_coverage")
        private Double minMatchCoverage;
        @JsonProperty("on_unmatched")
        private String onUnmatched;
        @JsonProperty("on_ambiguous")
        private String onAmbiguous;
        @JsonProperty("missing_value_policy")
        private String missingValuePolicy;
        @JsonProperty("overlay_tags")
        private List<String> overlayTags = new ArrayList<>();
        private Map<String, String> tags = new LinkedHashMap<>();
        @JsonProperty("reader_options")
        private Map<String, Object> readerOptions = new LinkedHashMap<>();
        @JsonProperty("feature_count")
        private int featureCount;
        @JsonProperty("segment_count")
        private int segmentCount;
        @JsonProperty("length_meters")
        private double lengthMeters;
    }
}
