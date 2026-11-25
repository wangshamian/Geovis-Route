package org.heigit.geovisroute.config.profile;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自定义路网（GeoJSON）配置。
 */
@Getter
@Setter
public class CustomRoadNetworkProperties {
    /**
     * GeoJSON 文件路径，支持 FeatureCollection、Feature、LineString、MultiLineString。
     */
    @JsonProperty("file")
    private String file;
    /**
     * 建图阶段按顺序处理的多个自定义路网输入源。每个来源可独立选择 add 或 overlay。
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
     * add：把 GeoJSON 作为新道路注入路网图；overlay：按几何匹配已有 OSM 边并覆盖限高限宽限重等属性。
     */
    @JsonProperty("mode")
    private String mode = "add";
    /**
     * add 模式下与已有路网节点做吸附的最大距离（米）。0 表示只按坐标去重，不做吸附。
     */
    @JsonProperty("snap_radius")
    private Double snapRadius = 25.0;
    /**
     * overlay 模式下，GeoJSON 线与已有 OSM 边的最大匹配距离（米）。
     */
    @JsonProperty("match_tolerance")
    private Double matchTolerance = 10.0;
    /**
     * overlay 模式下要覆盖的属性，GeoJSON properties 中同名的值会写入匹配到的边。
     */
    @JsonProperty("overlay_tags")
    private List<String> overlayTags = new ArrayList<>(List.of(
            "maxheight", "maxwidth", "maxweight", "maxlength", "maxaxleload",
            "maxgradient", "maxforddepth", "maxbridgeload"));
    /**
     * add 模式下使用的默认 OSM 标签，GeoJSON 要素自身的 properties 会覆盖同名标签。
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
