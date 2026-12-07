package org.heigit.geovisroute.config.profile;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自定义路网配置。
 */
@Getter
@Setter
public class CustomRoadNetworkProperties {
    /**
     * 路网文件路径。支持 OSM、GeoPackage、Shapefile、GeoJSON 和 CSV。
     */
    @JsonProperty("file")
    private String file;
    /**
     * 显式覆盖文件格式推断。可选值：osm、geopackage、shapefile、geojson、csv。
     */
    @JsonProperty("format")
    private String format;
    /**
     * GeoPackage 图层名，或 Shapefile 的要素类型名；为空时使用第一个图层。
     */
    @JsonProperty("layer")
    private String layer;
    /**
     * CSV 节点文件。节点文件至少包含 node_id、lon、lat 三列。
     */
    @JsonProperty("nodes_file")
    private String nodesFile;
    /**
     * CSV 分隔符，默认为逗号。
     */
    @JsonProperty("delimiter")
    private String delimiter = ",";
    /**
     * CSV 字符集，默认为 UTF-8。
     */
    @JsonProperty("charset")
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
    /**
     * 原始属性名到 OSM 标签名的映射，例如 road_type -> highway。
     */
    @JsonProperty("property_mapping")
    private Map<String, String> propertyMapping = new LinkedHashMap<>();
    /**
     * 建图阶段按顺序处理的多个路网输入源。所有来源统一转换为路网要素，并可独立选择 add 或 overlay。
     */
    @JsonProperty("sources")
    private List<CustomRoadSourceProperties> sources = new ArrayList<>();
    /**
     * 可选：引用版本库中某个路网的当前激活版本。建图时会导入该版本内固化保存的全部来源。
     */
    @JsonProperty("managed_network_id")
    private String managedNetworkId;
    /**
     * 版本库根目录，目录结构由路网版本管理接口维护。
     */
    @JsonProperty("managed_store_dir")
    private String managedStoreDir = "./road-networks";
    /**
     * add：把道路要素作为新道路注入路网图；overlay：按几何或稳定 ID 匹配已有边并覆盖限制属性。
     */
    @JsonProperty("mode")
    private String mode = "add";
    /**
     * add 模式下遇到已有道路时的处理策略。
     * append：始终新增边；overlay：优先按稳定 ID、再按几何匹配已有边，
     * 并用 overlay_tags 覆盖属性，未匹配到时才新增道路。
     */
    @JsonProperty("existing_road_strategy")
    private String existingRoadStrategy = "append";
    /**
     * add 模式下与已有路网节点做吸附的最大距离（米）。0 表示只按坐标去重，不做吸附。
     */
    @JsonProperty("snap_radius")
    private Double snapRadius = 25.0;
    /**
     * 外部来源端点之间的聚类容差（米）。
     */
    @JsonProperty("endpoint_snap_tolerance")
    private Double endpointSnapTolerance = 1.0;
    /**
     * 交叉点聚类容差（米）。
     */
    @JsonProperty("intersection_tolerance")
    private Double intersectionTolerance = 1.0;
    /**
     * 是否自动在来源内部交叉点处切分道路并建立路口。
     */
    @JsonProperty("split_intersections")
    private boolean splitIntersections = true;
    /**
     * 可选转向限制 CSV。
     */
    @JsonProperty("turn_restrictions_file")
    private String turnRestrictionsFile;
    /**
     * overlay 模式下，GeoJSON 线与已有 OSM 边的最大匹配距离（米）。
     */
    @JsonProperty("match_tolerance")
    private Double matchTolerance = 10.0;
    /**
     * overlay 匹配策略。geometry：只按几何匹配；stable_id_then_geometry：先按稳定道路 ID，
     * 未找到时再回退到几何匹配。
     */
    @JsonProperty("match_strategy")
    private String matchStrategy = "geometry";
    /**
     * 稳定道路 ID 所在列。匹配时会写入 add 模式新边的 road_id 键值。
     */
    @JsonProperty("stable_id_column")
    private String stableIdColumn;
    /**
     * 几何匹配的最低采样覆盖率，取值 0-1。为空或 0 时保持旧版宽松匹配。
     */
    @JsonProperty("min_match_coverage")
    private Double minMatchCoverage;
    /**
     * 未匹配到已有道路时的处理策略：warn 或 error。
     */
    @JsonProperty("on_unmatched")
    private String onUnmatched = "warn";
    /**
     * 一个要素匹配到多条边时的处理策略：all、best 或 error。
     */
    @JsonProperty("on_ambiguous")
    private String onAmbiguous = "all";
    /**
     * overlay 字段缺失时的处理策略：keep 保留原值，clear 显式清除该字段。
     */
    @JsonProperty("missing_value_policy")
    private String missingValuePolicy = "keep";
    /**
     * overlay 模式下要覆盖的属性，统一道路要素中的同名标签会写入匹配到的边。
     */
    @JsonProperty("overlay_tags")
    private List<String> overlayTags = new ArrayList<>(List.of(
            "maxheight", "maxwidth", "maxweight", "maxlength", "maxaxleload",
            "maxgradient", "maxforddepth", "maxbridgeload"));
    /**
     * add 模式下使用的默认 OSM 标签，来源要素自身的属性会覆盖同名标签。
     */
    @JsonProperty("tags")
    private Map<String, String> tags = new LinkedHashMap<>();
    /**
     * 运行时接口动态加载的路网记录存储目录，建图（重新导入 OSM）时会自动重放其中的记录。
     */
    @JsonProperty("storage_dir")
    private String storageDir = "./custom-roads";
    /**
     * 是否在建图时重放 storage_dir 中的运行期记录。关闭后，建图只使用 file/sources。
     */
    @JsonProperty("replay_storage")
    private boolean replayStorage = true;
}
