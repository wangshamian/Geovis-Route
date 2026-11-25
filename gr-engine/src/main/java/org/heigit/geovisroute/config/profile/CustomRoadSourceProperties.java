package org.heigit.geovisroute.config.profile;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/**
 * 建图阶段使用的一个自定义路网输入源。
 * <p>
 * 每个来源可以独立指定 add 或 overlay，便于在同一个 profile 中同时固化新增道路和属性替换。
 */
@Getter
@Setter
public class CustomRoadSourceProperties {
    @JsonProperty("file")
    private String file;

    @JsonProperty("mode")
    private String mode;

    @JsonProperty("snap_radius")
    private Double snapRadius;

    @JsonProperty("match_tolerance")
    private Double matchTolerance;

    @JsonProperty("overlay_tags")
    private List<String> overlayTags;

    @JsonProperty("tags")
    private Map<String, String> tags;
}
