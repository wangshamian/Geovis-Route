package org.heigit.geovisroute.api.controllers;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.graphhopper.GHRequest;
import com.graphhopper.OffRoadResponse;
import com.graphhopper.offroad.MilitaryRestrictions;
import com.graphhopper.offroad.MilitaryVehicleType;
import com.graphhopper.offroad.GeoJsonWaterCrossingProvider;
import com.graphhopper.offroad.GeoTiffWaterConditionProvider;
import com.graphhopper.offroad.ObstacleProvider;
import com.graphhopper.offroad.OffRoader;
import com.graphhopper.offroad.RasterWaterDepthProvider;
import com.graphhopper.offroad.RoadAccessProvider;
import com.graphhopper.offroad.RoadWaterCrossingEdgeFilter;
import com.graphhopper.offroad.WaterConditionProvider;
import com.graphhopper.offroad.WaterCrossingProvider;
import com.graphhopper.offroad.WaterDepthProvider;
import com.graphhopper.offroad.WorldCoverProvider;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.routing.ev.RoadEnvironment;
import com.graphhopper.routing.ev.VehicleSpeed;
import com.graphhopper.reader.dem.ElevationProvider;
import com.graphhopper.util.JsonFeature;
import com.graphhopper.util.PointList;
import com.graphhopper.util.DistanceCalcEarth;
import com.graphhopper.util.shapes.GHPoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.heigit.geovisroute.api.config.ApiEngineProperties;
import org.heigit.geovisroute.api.config.OffRoadProperties;
import org.heigit.geovisroute.common.EncoderNameEnum;
import org.heigit.geovisroute.routing.RoutingProfile;
import org.heigit.geovisroute.routing.RoutingProfileManager;
import org.heigit.geovisroute.routing.graphhopper.extensions.GRGraphHopperConfig;
import org.heigit.geovisroute.routing.graphhopper.extensions.HeavyVehicleAttributes;
import org.heigit.geovisroute.routing.graphhopper.extensions.VehicleLoadCharacteristicsFlags;
import org.heigit.geovisroute.routing.graphhopper.extensions.edgefilters.GeometryAvoidAreasEdgeFilter;
import org.heigit.geovisroute.routing.graphhopper.extensions.edgefilters.HeavyVehicleEdgeFilter;
import org.heigit.geovisroute.routing.graphhopper.extensions.offroad.GraphRoadAccessProvider;
import org.heigit.geovisroute.routing.graphhopper.extensions.parsers.FlagEncoderNames;
import org.heigit.geovisroute.routing.parameters.VehicleParameters;
import org.geotools.geojson.geom.GeometryJSON;
import org.locationtech.jts.geom.Geometry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 越野路径接口，基于 gr-engine 的 OffRoader 网格坡度分析实现。
 */
@RestController
@Tag(name = "Off Road Service", description = "基于坡度、地表、水深与军车通过性限制的越野及混合路径规划")
@RequestMapping
public class OffRoadAPI {

    private static final Logger LOGGER = LoggerFactory.getLogger(OffRoadAPI.class);
    private static final double MIN_GRID_INTERVAL = 10;
    private static final double MAX_GRID_INTERVAL = 1000;
    private static final double MIN_MAX_SLOPE = 1;
    private static final double MAX_MAX_SLOPE = 60;
    /**
     * 越野交通工具及其平均通行速度（km/h），用于估算耗时。
     */
    private static final Map<String, Double> VEHICLE_SPEEDS_KMH = Map.of(
            "offroad-car", 20.0,
            "offroad-truck", 15.0,
            "military-wheeled", 30.0,
            "military-tracked", 20.0,
            "military-logistics", 15.0,
            "military-hybrid", 25.0,
            "motorcycle", 35.0,
            "bicycle", 12.0,
            "foot", 5.0);
    /**
     * 各越野交通工具的默认最大涉水深度（米），请求可通过 maximum_ford_depth 覆盖。
     */
    private static final Map<String, Double> DEFAULT_FORD_DEPTHS_M = Map.of(
            "offroad-car", 0.5,
            "offroad-truck", 0.8,
            "military-wheeled", 0.8,
            "military-tracked", 1.0,
            "military-logistics", 0.5,
            "military-hybrid", 0.8,
            "motorcycle", 0.3,
            "bicycle", 0.2,
            "foot", 0.5);
    private static final String DEFAULT_VEHICLE = "offroad-car";
    /**
     * 公路与越野混合路由默认使用的路网 profile。
     */
    private static final String DEFAULT_HYBRID_PROFILE = "driving-military";
    /**
     * “越野隐蔽”策略下公路段代价系数：压低公路吸引力，使路径尽量避开道路。
     */
    private static final double HYBRID_ROAD_PENALTY = 3.0;
    /**
     * 高程剖面最多返回的采样点数量。
     */
    private static final int MAX_PROFILE_SAMPLES = 128;

    private final ApiEngineProperties apiEngineProperties;
    /**
     * 越野路径默认参数（网格间距、坡度阈值、超时、走廊宽度等）。
     */
    private final OffRoadProperties offRoadProperties;
    /**
     * 地表覆盖提供者（WorldCover），决定禁行区域与越野速度折减，未配置时为 null。
     */
    private final ObstacleProvider obstacleProvider;
    /**
     * WorldCover 彩色预览图与元数据，供前端影像图层叠加，未配置时为 null。
     */
    private final byte[] worldCoverPreview;
    private final String worldCoverMetaJson;
    /**
     * 离线水深栅格，未配置时为 null。
     */
    private final WaterDepthProvider waterDepthProvider;
    @Value("${ors.offroad.water_model_root:./data/military-offroad/water}")
    private String waterModelRoot;
    private volatile ElevationProvider elevationProvider;
    /**
     * SRTM 高程数据源在创建瓦片 DataAccess 时不是线程安全的，
     * 多个越野请求并发访问同一瓦片会抛 "DataAccess ... has already been created"，这里串行化计算。
     */
    private final Object offroadLock = new Object();

    public OffRoadAPI(ApiEngineProperties apiEngineProperties,
                      OffRoadProperties offRoadProperties,
                      @Value("${ors.offroad.worldcover_image:}") String worldCoverImage,
                      @Value("${ors.offroad.worldcover_meta:}") String worldCoverMeta,
                      @Value("${ors.offroad.water_depth_image:}") String waterDepthImage,
                      @Value("${ors.offroad.water_depth_meta:}") String waterDepthMeta) {
        this.apiEngineProperties = apiEngineProperties;
        this.offRoadProperties = offRoadProperties;
        Path worldCoverImagePath = resolveRegularFile(worldCoverImage);
        Path worldCoverMetaPath = resolveRegularFile(worldCoverMeta);
        this.obstacleProvider = createWorldCoverProvider(worldCoverImagePath, worldCoverMetaPath);
        this.worldCoverPreview = readWorldCoverPreview(worldCoverImagePath);
        this.worldCoverMetaJson = readWorldCoverMeta(worldCoverMetaPath);
        Path waterDepthImagePath = resolveRegularFile(waterDepthImage);
        Path waterDepthMetaPath = resolveRegularFile(waterDepthMeta);
        this.waterDepthProvider = createWaterDepthProvider(waterDepthImagePath, waterDepthMetaPath);
    }

    private Path resolveRegularFile(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        Path path = Paths.get(configured);
        if (!Files.isRegularFile(path)) {
            LOGGER.warn("文件不存在，已跳过加载：{}", path.toAbsolutePath());
            return null;
        }
        return path;
    }

    private WorldCoverProvider createWorldCoverProvider(Path imagePath, Path metaPath) {
        if (imagePath == null || metaPath == null) {
            return null;
        }
        try {
            WorldCoverProvider provider = new WorldCoverProvider(imagePath, metaPath);
            LOGGER.info("已加载地表覆盖栅格：{}（{} x {}）", imagePath.toAbsolutePath(),
                    provider.getWidth(), provider.getHeight());
            return provider;
        } catch (IOException e) {
            LOGGER.warn("地表覆盖栅格加载失败，已跳过：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 读取与类别栅格同名的彩色预览图，如 worldcover-taipei.png -> worldcover-taipei-preview.png。
     */
    private byte[] readWorldCoverPreview(Path imagePath) {
        if (imagePath == null) {
            return null;
        }
        String fileName = imagePath.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String previewName = dot > 0
                ? fileName.substring(0, dot) + "-preview" + fileName.substring(dot)
                : fileName + "-preview";
        Path previewPath = imagePath.resolveSibling(previewName);
        try {
            return Files.readAllBytes(previewPath);
        } catch (IOException e) {
            LOGGER.warn("地表覆盖预览图读取失败：{}", e.getMessage());
            return null;
        }
    }

    private String readWorldCoverMeta(Path metaPath) {
        if (metaPath == null) {
            return null;
        }
        try {
            return Files.readString(metaPath, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("地表覆盖元数据读取失败：{}", e.getMessage());
            return null;
        }
    }

    private WaterDepthProvider createWaterDepthProvider(Path imagePath, Path metaPath) {
        if (imagePath == null || metaPath == null) {
            return null;
        }
        try {
            RasterWaterDepthProvider provider = new RasterWaterDepthProvider(imagePath, metaPath);
            LOGGER.info("已加载水深栅格：{}（{} x {}，来源：{}）", imagePath.toAbsolutePath(),
                    provider.getWidth(), provider.getHeight(), provider.getSource());
            return provider;
        } catch (IOException e) {
            LOGGER.warn("水深栅格加载失败，已跳过：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 返回地表覆盖元数据（bbox、宽高），供前端定位影像图层。
     */
    @GetMapping(value = "/offroad/worldcover", produces = "application/json;charset=UTF-8")
    @Operation(description = "返回地表覆盖栅格的 bbox 与尺寸", summary = "WorldCover Metadata")
    public ResponseEntity<String> worldCoverMeta() {
        if (worldCoverMetaJson == null) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(worldCoverMetaJson);
    }

    /**
     * 返回地表覆盖彩色预览图，前端以单张影像叠加，避免逐要素渲染。
     */
    @GetMapping(value = "/offroad/worldcover.png", produces = "image/png")
    @Operation(description = "返回地表覆盖彩色预览图", summary = "WorldCover Preview")
    public ResponseEntity<byte[]> worldCoverPreview() {
        if (worldCoverPreview == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header("Cache-Control", "max-age=3600")
                .body(worldCoverPreview);
    }

    @PostMapping(value = "/offroad", produces = "application/json;charset=UTF-8")
    @Operation(description = "根据军车类型和通过性限制计算越野路径，返回路径、统计、障碍与限制命中信息",
            summary = "Off Road Service")
    public ResponseEntity<Object> offroad(@RequestBody OffRoadRequest request) {
        return computeOffRoad(request, false);
    }

    @PostMapping(value = "/hybrid", produces = "application/json;charset=UTF-8")
    @Operation(description = "军车公路与越野混合路由：公路先执行通过性过滤，越野执行坡度、水深与禁行区判定，返回分段与任务约束结果",
            summary = "Hybrid Road/Off Road Service")
    public ResponseEntity<Object> hybrid(@RequestBody OffRoadRequest request) {
        return computeOffRoad(request, true);
    }

    private ResponseEntity<Object> computeOffRoad(OffRoadRequest request, boolean forceHybrid) {
        if (request.coordinates() == null || request.coordinates().size() < 2) {
            return ResponseEntity.badRequest().body(Map.of("error", "coordinates 至少需要起点和终点两个坐标"));
        }

        List<GHPoint> points = new ArrayList<>();
        for (List<Double> coordinate : request.coordinates()) {
            if (coordinate == null || coordinate.size() < 2) {
                return ResponseEntity.badRequest().body(Map.of("error", "坐标格式应为 [经度, 纬度]"));
            }
            Double lon = coordinate.get(0);
            Double lat = coordinate.get(1);
            if (lon == null || lat == null || lon.isNaN() || lat.isNaN()) {
                return ResponseEntity.badRequest().body(Map.of("error", "坐标不能为空或 NaN"));
            }
            if (lon < -180 || lon > 180 || lat < -90 || lat > 90) {
                return ResponseEntity.badRequest().body(Map.of("error", "坐标超出范围：经度需在 -180~180，纬度需在 -90~90"));
            }
            points.add(new GHPoint(lat, lon));
        }

        // grid_interval 与 max_slope 由前端传入（默认值在前端页面维护），后端不再提供配置默认值
        if (request.gridInterval() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "grid_interval 为必填参数"));
        }
        double gridInterval = request.gridInterval();
        if (gridInterval < MIN_GRID_INTERVAL || gridInterval > MAX_GRID_INTERVAL) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    String.format("grid_interval 需在 %.0f~%.0f 米之间", MIN_GRID_INTERVAL, MAX_GRID_INTERVAL)));
        }
        if (request.maxSlope() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "max_slope 为必填参数"));
        }
        double maxSlope = request.maxSlope();
        if (maxSlope < MIN_MAX_SLOPE || maxSlope > MAX_MAX_SLOPE) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    String.format("max_slope 需在 %.0f~%.0f 度之间", MIN_MAX_SLOPE, MAX_MAX_SLOPE)));
        }
        boolean defaultVehicle = request.vehicle() == null || request.vehicle().isBlank();
        String vehicle = defaultVehicle ? DEFAULT_VEHICLE : request.vehicle().trim();
        Double speedKmh = VEHICLE_SPEEDS_KMH.get(vehicle);
        if (speedKmh == null) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "不支持的 vehicle：" + vehicle + "，可选值：" + String.join(", ", VEHICLE_SPEEDS_KMH.keySet())));
        }
        // 未指定车型时，默认车型的速度取配置值，显式指定车型时仍以车型速度为准
        if (defaultVehicle) {
            speedKmh = offRoadProperties.getOffroadSpeedKmh();
        }

        GHRequest ghRequest = new GHRequest(points);
        ghRequest.putHint("grid_interval", gridInterval);
        ghRequest.putHint("max_slope", maxSlope);
        // 其余越野参数不对外暴露，统一取配置默认值，由 OffRoader 按 hint 覆盖常量默认值
        ghRequest.putHint("max_cells", offRoadProperties.getMaxCells());
        ghRequest.putHint("max_hybrid_cells", offRoadProperties.getMaxHybridCells());
        ghRequest.putHint("timeout_ms", offRoadProperties.getTimeoutMs());
        ghRequest.putHint("corridor_min_meters", offRoadProperties.getCorridorMinMeters());
        ghRequest.putHint("corridor_max_meters", offRoadProperties.getCorridorMaxMeters());
        ghRequest.putHint("corridor_ratio", offRoadProperties.getCorridorRatio());
        ghRequest.putHint("min_surface_factor", offRoadProperties.getMinSurfaceFactor());
        ghRequest.putHint("min_road_speed_kmh", offRoadProperties.getMinRoadSpeedKmh());

        // 是否混合由接口决定：/offroad 恒为纯越野，/hybrid 恒为公路+越野
        boolean hybrid = forceHybrid;
        String hybridProfile = request.profile() == null || request.profile().isBlank()
                ? DEFAULT_HYBRID_PROFILE : request.profile().trim();
        // 军车细分类型现在同时作用于纯越野与混合路由，默认轮式以保持旧请求兼容。
        MilitaryVehicleType militaryVehicleType;
        try {
            militaryVehicleType = resolveMilitaryVehicleType(request.militaryType(), vehicle);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
        double offroadSpeedKmh = request.offroadSpeedKmh() == null
                ? (hybrid ? militaryVehicleType.getBaseSpeedKmh() : speedKmh)
                : request.offroadSpeedKmh();
        if (offroadSpeedKmh <= 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "offroad_speed_kmh 需为正数"));
        }
        MilitaryRestrictions militaryRestrictions;
        try {
            militaryRestrictions = buildMilitaryRestrictions(request, militaryVehicleType, vehicle, hybrid);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
        double fordDepthLimit = militaryRestrictions.maximumFordDepthMeters();
        // 路线策略：时间最优不施加偏好；公路优先惩罚越野段；越野隐蔽惩罚公路段
        String strategy = request.strategy() == null || request.strategy().isBlank()
                ? "road" : request.strategy().trim().toLowerCase();
        String strategyLabel;
        double offroadPenalty;
        double roadPenalty;
        switch (strategy) {
            case "time" -> {
                strategyLabel = "时间最优";
                offroadPenalty = 1;
                roadPenalty = 1;
            }
            case "road" -> {
                strategyLabel = "公路优先";
                offroadPenalty = request.offroadPenalty() == null
                        ? (hybrid ? militaryVehicleType.getDefaultRoadPenalty() : offRoadProperties.getOffroadPenalty())
                        : request.offroadPenalty();
                roadPenalty = 1;
            }
            case "conceal" -> {
                strategyLabel = "越野隐蔽";
                offroadPenalty = 1;
                roadPenalty = HYBRID_ROAD_PENALTY;
            }
            default -> {
                return ResponseEntity.badRequest().body(Map.of("error", "strategy 仅支持 time、road、conceal"));
            }
        }
        if (offroadPenalty < 1) {
            return ResponseEntity.badRequest().body(Map.of("error", "offroad_penalty 不能小于 1"));
        }
        WaterRuntime waterRuntime = null;
        try {
            waterRuntime = createWaterRuntime(request.waterModel(), gridInterval);
        } catch (IOException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
        RoadAccessProvider roadAccessProvider = null;
        if (hybrid) {
            try {
                roadAccessProvider = createRoadAccessProvider(
                        hybridProfile, gridInterval, militaryRestrictions,
                        waterRuntime, offroadSpeedKmh);
            } catch (IllegalArgumentException | UnsupportedOperationException e) {
                if (waterRuntime != null) {
                    waterRuntime.close();
                }
                return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
            }
        }
        ghRequest.putHint("hybrid", hybrid);
        ghRequest.putHint("offroad_speed_kmh", offroadSpeedKmh);
        ghRequest.putHint("offroad_penalty", offroadPenalty);
        ghRequest.putHint("road_penalty", roadPenalty);
        if (militaryRestrictions.maxModeSwitches() < Integer.MAX_VALUE) {
            // 超过任务切换上限时由搜索阶段承担额外代价，后处理阶段再做硬校验。
            ghRequest.putHint("mode_switch_penalty", 300);
        }

        ElevationProvider elevationProvider = resolveElevationProvider();
        OffRoadResponse offRoadResponse;
        try {
            synchronized (offroadLock) {
                OffRoader offRoader = new OffRoader(elevationProvider, roadAccessProvider);
                offRoader.setMilitaryVehicleType(militaryVehicleType);
                offRoader.setObstacleProvider(obstacleProvider);
                offRoader.setWaterDepthProvider(waterDepthProvider);
                offRoader.setMilitaryRestrictions(militaryRestrictions);
                if (waterRuntime != null) {
                    offRoader.setWaterConditionProvider(waterRuntime.conditionProvider());
                    offRoader.setWaterCrossingProvider(waterRuntime.crossingProvider());
                    offRoader.setWaterObservationTime(waterRuntime.observationTime());
                }
                offRoadResponse = offRoader.offroad(ghRequest);
            }
        } catch (IllegalArgumentException e) {
            if (waterRuntime != null) {
                waterRuntime.close();
            }
            // 网格数量超限、计算超时等参数相关问题统一返回 400
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }

        PointList pointList = offRoadResponse.getOffRoadPoints();
        List<double[]> coordinates = new ArrayList<>();
        if (pointList != null) {
            // OffRoader 已按起点到终点输出，无需再翻转
            for (int i = 0; i < pointList.size(); i++) {
                coordinates.add(new double[]{pointList.getLon(i), pointList.getLat(i)});
            }
        }

        Map<String, Object> geometry = new LinkedHashMap<>();
        geometry.put("type", "LineString");
        geometry.put("coordinates", coordinates);

        double distance = calcDistance(coordinates);
        Map<String, Object> elevation;
        synchronized (offroadLock) {
            // 高程采样同样访问 SRTM 数据源，必须与路径计算串行
            elevation = buildElevationProfile(elevationProvider, coordinates);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("geometry", geometry);
        result.put("grid_interval", gridInterval);
        result.put("max_slope", maxSlope);
        result.put("vehicle", vehicle);
        result.put("speed_kmh", speedKmh);
        result.put("hybrid", hybrid);
        Map<String, Object> appliedConstraints = new LinkedHashMap<>();
        appliedConstraints.put("military_type", militaryVehicleType.getValue());
        appliedConstraints.put("maximum_gradient", militaryRestrictions.maximumGradientPercent());
        appliedConstraints.put("maximum_ford_depth", militaryRestrictions.maximumFordDepthMeters());
        appliedConstraints.put("maximum_bridge_load", militaryRestrictions.maximumBridgeLoadTons());
        appliedConstraints.put("max_lateral_slope", militaryRestrictions.maxLateralSlopeDegrees());
        appliedConstraints.put("min_ground_bearing_kpa", militaryRestrictions.minGroundBearingKpa());
        appliedConstraints.put("height", militaryRestrictions.heightMeters());
        appliedConstraints.put("width", militaryRestrictions.widthMeters());
        appliedConstraints.put("length", militaryRestrictions.lengthMeters());
        appliedConstraints.put("weight", militaryRestrictions.weightTons());
        appliedConstraints.put("axleload", militaryRestrictions.axleLoadTons());
        appliedConstraints.put("hazmat", militaryRestrictions.hazmat());
        appliedConstraints.put("data_policy", militaryRestrictions.dataPolicy());
        appliedConstraints.put("max_offroad_ratio", militaryRestrictions.maxOffroadRatio());
        appliedConstraints.put("max_mode_switches", militaryRestrictions.maxModeSwitches());
        appliedConstraints.put("allow_offroad_bypass", militaryRestrictions.allowOffroadBypass());
        appliedConstraints.put("maximum_ford_length", militaryRestrictions.maximumFordLengthMeters());
        appliedConstraints.put("maximum_flow_velocity_mps", militaryRestrictions.maximumFlowVelocityMps());
        appliedConstraints.put("maximum_bed_softness", militaryRestrictions.maximumBedSoftness());
        appliedConstraints.put("maximum_entry_slope", militaryRestrictions.maximumEntrySlopeDegrees());
        appliedConstraints.put("maximum_exit_slope", militaryRestrictions.maximumExitSlopeDegrees());
        appliedConstraints.put("maximum_water_rise_m_per_h",
                militaryRestrictions.maximumWaterRiseMetersPerHour());
        appliedConstraints.put("minimum_crossing_width_m",
                militaryRestrictions.minimumCrossingWidthMeters());
        appliedConstraints.put("safety_margin_depth_m", militaryRestrictions.safetyMarginDepthMeters());
        appliedConstraints.put("safety_margin_width_m", militaryRestrictions.safetyMarginWidthMeters());
        appliedConstraints.put("effective_max_slope",
                round1(militaryRestrictions.effectiveMaxSlopeDegrees(maxSlope)));
        result.put("constraints", appliedConstraints);
        result.put("military_type", militaryVehicleType.getValue());
        result.put("military_type_label", militaryVehicleType.getLabel());
        if (waterRuntime != null) {
            Map<String, Object> waterModel = new LinkedHashMap<>();
            waterModel.put("domain", waterRuntime.domain());
            waterModel.put("scenario", waterRuntime.scenario());
            waterModel.put("water_surface_mode", waterRuntime.surfaceMode());
            waterModel.put("observation_time", waterRuntime.observationTime());
            waterModel.put("observed_at", waterRuntime.observedAt());
            waterModel.put("valid_until", waterRuntime.validUntil());
            waterModel.put("vertical_datum", waterRuntime.verticalDatum());
            waterModel.put("data_policy", waterRuntime.dataPolicy());
            result.put("water_model", waterModel);
            result.put("water_crossings", toWaterCrossingItems(offRoadResponse.getWaterCrossings()));
        }
        if (hybrid) {
            result.put("profile", hybridProfile);
            result.put("offroad_speed_kmh", offroadSpeedKmh);
            result.put("strategy", strategy);
            result.put("strategy_label", strategyLabel);
            result.put("offroad_penalty", offroadPenalty);
            // 分段明细：按公路/越野连续段给出里程、耗时与起止坐标
            List<Map<String, Object>> segments = new ArrayList<>();
            int segmentIndex = 0;
            for (OffRoadResponse.Segment segment : offRoadResponse.getSegments()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("index", ++segmentIndex);
                item.put("type", segment.isOnRoad() ? "road" : "offroad");
                item.put("distance", round1(segment.getDistance()));
                item.put("duration", segment.getDuration());
                item.put("start", List.of(round6(segment.getStartLon()), round6(segment.getStartLat())));
                item.put("end", List.of(round6(segment.getEndLon()), round6(segment.getEndLat())));
                // 该段经过的网格中心点，前端按段着色绘制
                List<List<Double>> segmentCoordinates = new ArrayList<>();
                for (com.graphhopper.util.shapes.GHPoint point : segment.getPoints()) {
                    segmentCoordinates.add(List.of(round6(point.lon), round6(point.lat)));
                }
                item.put("coordinates", segmentCoordinates);
                // 展示用信息：道路类型/名称、行进方向、坡度与爬升下降、切换原因
                item.put("road_type", segment.getRoadLabel());
                item.put("road_names", segment.getRoadNames());
                List<Map<String, Object>> directions = new ArrayList<>();
                for (OffRoadResponse.DirectionSlice direction : segment.getDirections()) {
                    Map<String, Object> slice = new LinkedHashMap<>();
                    slice.put("label", direction.getLabel());
                    slice.put("distance", Math.round(direction.getDistance()));
                    directions.add(slice);
                }
                item.put("directions", directions);
                item.put("avg_slope", round1(segment.getAvgSlope()));
                item.put("max_slope", round1(segment.getMaxSlope()));
                item.put("ascent", Math.round(segment.getAscent()));
                item.put("descent", Math.round(segment.getDescent()));
                item.put("reason", segment.getReason());
                // 越野段经过的地表构成与速度折减，供前端说明减速原因
                item.put("surfaces", toSurfaceItems(segment.getSurfaces()));
                segments.add(item);
            }
            result.put("segments", segments);
        }
        result.put("point_count", coordinates.size());
        // 纯越野路径沿途的地表构成，按里程从多到少
        result.put("surfaces", toSurfaceItems(offRoadResponse.getPathSurfaces()));
        if (!hybrid) {
            // 地形时间线：从起点算起何时进入何种地形、实际速度、该地形走了多远
            result.put("surface_timeline", toTerrainItems(offRoadResponse.getPathTerrain()));
        }
        Map<String, Object> waterDepth = buildWaterDepthProfile(waterDepthProvider, coordinates);
        if (waterDepth != null) {
            mergeWaterDepthIntoSamples(elevation, waterDepth);
            result.put("water_depth", waterDepth);
        }
        Map<String, Object> dynamicWater = buildDynamicWaterProfile(waterRuntime, coordinates);
        if (dynamicWater != null) {
            mergeDynamicWaterIntoSamples(elevation, dynamicWater);
            result.put("dynamic_water", dynamicWater);
        }
        result.put("summary", buildSummary(distance, elevation, waterDepth, fordDepthLimit,
                offRoadResponse, speedKmh, hybrid));
        if (!offRoadResponse.getWarnings().isEmpty()) {
            result.put("warnings", offRoadResponse.getWarnings());
        }
        if (!offRoadResponse.getConstraintViolations().isEmpty()) {
            result.put("constraint_violations", offRoadResponse.getConstraintViolations());
        }
        if (coordinates.isEmpty()) {
            // 无可行路径时给出可操作的提示，便于前端直接展示
            result.put("message", offRoadResponse.getMessage() == null
                    ? "未找到满足坡度、军车通过性和任务限制的可行路径，请检查阈值或调整起终点位置"
                    : offRoadResponse.getMessage());
        }
        if (elevation != null) {
            result.put("elevation", elevation);
        }

        JsonFeature barrierFeature = offRoadResponse.getBarrierFeature();
        if (barrierFeature != null && barrierFeature.getGeometry() != null) {
            result.put("barriers", barrierFeature.getGeometry());
        }
        if (waterRuntime != null) {
            waterRuntime.close();
        }
        return ResponseEntity.ok(result);
    }

    /**
     * 汇总路径长度、预计耗时、坡度与障碍数量等统计信息。
     * 混合路由的耗时取搜索过程中累计的实际用时，并补充公路/越野里程与公路占比。
     */
    private Map<String, Object> buildSummary(double distance, Map<String, Object> elevation,
                                             Map<String, Object> waterDepth, double fordDepthLimit,
                                             OffRoadResponse response, double speedKmh, boolean hybrid) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("distance", round1(distance));
        if (hybrid) {
            summary.put("duration", response.getDurationSeconds() > 0
                    ? response.getDurationSeconds()
                    : Math.round(distance / (speedKmh / 3.6)));
            double roadDistance = response.getRoadDistance();
            double offRoadDistance = response.getOffRoadDistance();
            summary.put("road_distance", round1(roadDistance));
            summary.put("offroad_distance", round1(offRoadDistance));
            double total = roadDistance + offRoadDistance;
            summary.put("road_ratio", total > 0 ? round1(roadDistance / total * 100) : 0.0);
        } else {
            // 纯越野的耗时为搜索累计值，已包含坡度与地表类型导致的速度折减
            summary.put("duration", response.getDurationSeconds() > 0
                    ? response.getDurationSeconds()
                    : Math.round(distance / (speedKmh / 3.6)));
        }
        summary.put("max_slope", elevation == null ? null : elevation.get("max_slope"));
        summary.put("avg_slope", elevation == null ? null : elevation.get("avg_slope"));
        summary.put("ascend", elevation == null ? null : elevation.get("ascend"));
        summary.put("descend", elevation == null ? null : elevation.get("descend"));
        summary.put("barrier_count", response.getBarrierCount());
        // 因特殊地表（水体/湿地/冰雪/红树林）禁行而被排除的网格，说明路径为何绕行
        summary.put("blocked_cells", response.getBlockedCellCount());
        summary.put("blocked_surfaces", response.getBlockedSurfaceCounts());
        summary.put("blocked_road_cells", response.getBlockedRoadCellCount());
        summary.put("mode_switches", response.getModeSwitchCount());
        if (!response.getWaterCrossings().isEmpty()) {
            summary.put("water_crossings_evaluated", response.getWaterCrossings().size());
            summary.put("blocked_by_depth", countWaterReason(response, "水深"));
            summary.put("blocked_by_length", countWaterReason(response, "涉水长度"));
            summary.put("blocked_by_flow", countWaterReason(response, "流速"));
            summary.put("blocked_by_bearing", countWaterReason(response, "承载力"));
            summary.put("blocked_by_width", countWaterReason(response, "净宽"));
            summary.put("blocked_by_slope", countWaterReason(response, "坡"));
            summary.put("blocked_by_water_rise", countWaterReason(response, "上涨"));
            summary.put("blocked_by_height", countWaterReason(response, "净高"));
            summary.put("blocked_by_bridge_load", countWaterReason(response, "承载"));
        }
        double total = response.getRoadDistance() + response.getOffRoadDistance();
        summary.put("offroad_ratio", total > 0
                ? round1(response.getOffRoadDistance() / total * 100) : 0.0);
        summary.put("ford_depth_limit", round1(fordDepthLimit));
        if (waterDepth != null) {
            Object maxWaterDepth = waterDepth.get("max_depth");
            summary.put("max_water_depth", maxWaterDepth);
            summary.put("water_distance", waterDepth.get("water_distance"));
            summary.put("water_crossings", waterDepth.get("crossings_count"));
            summary.put("exceeds_ford_depth", maxWaterDepth instanceof Number
                    && ((Number) maxWaterDepth).doubleValue() > fordDepthLimit);
        }
        return summary;
    }

    private long countWaterReason(OffRoadResponse response, String token) {
        return response.getWaterCrossings().stream()
                .filter(com.graphhopper.offroad.WaterCrossingEvaluation::blocked)
                .filter(item -> item.reasons().stream().anyMatch(reason -> reason.contains(token)))
                .count();
    }

    /**
     * 地表构成转成前端展示结构：名称、里程（米）与速度折减系数。
     */
    private List<Map<String, Object>> toSurfaceItems(List<OffRoadResponse.SurfaceSlice> surfaces) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (surfaces == null) {
            return items;
        }
        for (OffRoadResponse.SurfaceSlice surface : surfaces) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", surface.getLabel());
            item.put("distance", Math.round(surface.getDistance()));
            item.put("speed_factor", surface.getSpeedFactor());
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> toWaterCrossingItems(
            List<com.graphhopper.offroad.WaterCrossingEvaluation> crossings) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (com.graphhopper.offroad.WaterCrossingEvaluation crossing : crossings) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", crossing.crossingId());
            item.put("type", crossing.crossingType());
            item.put("length_m", nullableRound1(crossing.lengthMeters()));
            item.put("clear_width_m", nullableRound2(crossing.clearWidthMeters()));
            item.put("clear_height_m", nullableRound2(crossing.clearHeightMeters()));
            item.put("max_bridge_load_t", nullableRound1(crossing.maxBridgeLoadTons()));
            item.put("current_depth_m", nullableRound2(crossing.currentDepthMeters()));
            item.put("predicted_depth_m", nullableRound2(crossing.predictedDepthMeters()));
            item.put("flow_mps", nullableRound2(crossing.flowVelocityMps()));
            item.put("bed_bearing_kpa", nullableRound1(crossing.bedBearingKpa()));
            item.put("effective_bearing_kpa", nullableRound1(crossing.effectiveBearingKpa()));
            item.put("softness", nullableRound2(crossing.softness()));
            item.put("entry_slope_deg", nullableRound1(crossing.entrySlopeDegrees()));
            item.put("exit_slope_deg", nullableRound1(crossing.exitSlopeDegrees()));
            item.put("water_rise_m_per_h", nullableRound2(crossing.waterRiseMetersPerHour()));
            item.put("status", crossing.blocked() ? "blocked" : "passed");
            item.put("speed_factor", round2(crossing.speedFactor()));
            item.put("reasons", crossing.reasons());
            item.put("warnings", crossing.warnings());
            item.put("source", crossing.source());
            items.add(item);
        }
        return items;
    }

    private Double nullableRound1(Double value) {
        return value == null ? null : round1(value);
    }

    private Double nullableRound2(Double value) {
        return value == null ? null : round2(value);
    }

    private double round2(double value) {
        return Math.round(value * 100) / 100.0;
    }

    /**
     * 地形时间线转成前端展示结构：地形名称、起始时间（秒）、耗时、里程与实际速度。
     */
    private List<Map<String, Object>> toTerrainItems(List<OffRoadResponse.TerrainSlice> terrain) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (terrain == null) {
            return items;
        }
        int index = 0;
        for (OffRoadResponse.TerrainSlice slice : terrain) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", ++index);
            item.put("label", slice.getLabel());
            item.put("start_distance", Math.round(slice.getStartDistance()));
            item.put("start_time", Math.round(slice.getStartSeconds()));
            item.put("duration", Math.round(slice.getDuration()));
            item.put("distance", Math.round(slice.getDistance()));
            item.put("speed_kmh", round1(slice.getSpeedKmh()));
            item.put("speed_factor", slice.getSpeedFactor());
            items.add(item);
        }
        return items;
    }

    MilitaryRestrictions buildMilitaryRestrictions(OffRoadRequest request,
                                                   MilitaryVehicleType vehicleType,
                                                   String vehicle,
                                                   boolean hybrid) {
        RestrictionsRequest requested = request.restrictions();
        HybridConstraintsRequest hybridConstraints = request.hybridConstraints();
        boolean militaryVehicle = hybrid
                || vehicle.startsWith("military-")
                || request.militaryType() != null && !request.militaryType().isBlank();

        double maximumGradient = requested != null && requested.maximumGradient() != null
                ? requested.maximumGradient()
                : militaryVehicle ? vehicleType.getDefaultMaximumGradientPercent() : 0;
        double maximumFordDepth;
        if (requested != null && requested.maximumFordDepth() != null) {
            maximumFordDepth = requested.maximumFordDepth();
        } else if (request.maximumFordDepth() != null) {
            maximumFordDepth = request.maximumFordDepth();
        } else {
            maximumFordDepth = militaryVehicle
                    ? vehicleType.getDefaultMaximumFordDepthMeters()
                    : DEFAULT_FORD_DEPTHS_M.getOrDefault(vehicle, 0.5);
        }
        double maximumBridgeLoad = requested == null || requested.maximumBridgeLoad() == null
                ? 0 : requested.maximumBridgeLoad();
        double maxLateralSlope = requested != null && requested.maxLateralSlope() != null
                ? requested.maxLateralSlope()
                : militaryVehicle ? vehicleType.getDefaultMaxLateralSlopeDegrees() : 0;
        double minGroundBearing = requested == null || requested.minGroundBearingKpa() == null
                ? 0 : requested.minGroundBearingKpa();
        double height = requested == null || requested.height() == null ? 0 : requested.height();
        double width = requested == null || requested.width() == null ? 0 : requested.width();
        double length = requested == null || requested.length() == null ? 0 : requested.length();
        double weight = requested == null || requested.weight() == null ? 0 : requested.weight();
        double axleLoad = requested == null || requested.axleLoad() == null ? 0 : requested.axleLoad();
        double maximumFordLength = requested == null || requested.maximumFordLength() == null
                ? 0 : requested.maximumFordLength();
        double maximumFlowVelocity = requested == null || requested.maximumFlowVelocityMps() == null
                ? 0 : requested.maximumFlowVelocityMps();
        double maximumBedSoftness = requested == null || requested.maximumBedSoftness() == null
                ? 1 : requested.maximumBedSoftness();
        double maximumEntrySlope = requested == null || requested.maximumEntrySlope() == null
                ? 0 : requested.maximumEntrySlope();
        double maximumExitSlope = requested == null || requested.maximumExitSlope() == null
                ? 0 : requested.maximumExitSlope();
        double maximumWaterRise = requested == null || requested.maximumWaterRiseMPerH() == null
                ? 0 : requested.maximumWaterRiseMPerH();
        double minimumCrossingWidth = requested == null || requested.minimumCrossingWidthM() == null
                ? 0 : requested.minimumCrossingWidthM();
        double safetyMarginDepth = requested == null || requested.safetyMarginDepthM() == null
                ? 0 : requested.safetyMarginDepthM();
        double safetyMarginWidth = requested == null || requested.safetyMarginWidthM() == null
                ? 0 : requested.safetyMarginWidthM();
        boolean hazmat = requested != null && Boolean.TRUE.equals(requested.hazmat());
        String dataPolicy = requested != null && requested.dataPolicy() != null
                ? requested.dataPolicy()
                : request.waterModel() != null && request.waterModel().dataPolicy() != null
                ? request.waterModel().dataPolicy()
                : request.dataPolicy() == null ? MilitaryRestrictions.DATA_POLICY_WARN : request.dataPolicy();

        requireRange("maximum_gradient", maximumGradient, 0, 100);
        requireRange("maximum_ford_depth", maximumFordDepth, 0, 10);
        requireRange("maximum_bridge_load", maximumBridgeLoad, 0, 500);
        requireRange("max_lateral_slope", maxLateralSlope, 0, 60);
        requireRange("min_ground_bearing_kpa", minGroundBearing, 0, 1000);
        requireRange("height", height, 0, 20);
        requireRange("width", width, 0, 10);
        requireRange("length", length, 0, 50);
        requireRange("weight", weight, 0, 200);
        requireRange("axleload", axleLoad, 0, 100);
        requireRange("maximum_ford_length", maximumFordLength, 0, 1000);
        requireRange("maximum_flow_velocity_mps", maximumFlowVelocity, 0, 20);
        requireRange("maximum_bed_softness", maximumBedSoftness, 0, 1);
        requireRange("maximum_entry_slope", maximumEntrySlope, 0, 60);
        requireRange("maximum_exit_slope", maximumExitSlope, 0, 60);
        requireRange("maximum_water_rise_m_per_h", maximumWaterRise, 0, 10);
        requireRange("minimum_crossing_width_m", minimumCrossingWidth, 0, 50);
        requireRange("safety_margin_depth_m", safetyMarginDepth, 0, 5);
        requireRange("safety_margin_width_m", safetyMarginWidth, 0, 5);

        double maxOffroadRatio = hybrid && hybridConstraints != null
                && hybridConstraints.maxOffroadRatio() != null
                ? hybridConstraints.maxOffroadRatio() : 1;
        int maxModeSwitches = hybrid && hybridConstraints != null
                && hybridConstraints.maxModeSwitches() != null
                ? hybridConstraints.maxModeSwitches() : Integer.MAX_VALUE;
        boolean allowOffroadBypass = !hybrid
                || hybridConstraints != null && Boolean.TRUE.equals(hybridConstraints.allowOffroadBypass());
        if (maxOffroadRatio < 0 || maxOffroadRatio > 1) {
            throw new IllegalArgumentException("max_offroad_ratio 需在 0~1 之间");
        }
        if (maxModeSwitches < 0) {
            throw new IllegalArgumentException("max_mode_switches 不能小于 0");
        }

        return new MilitaryRestrictions(
                maximumGradient,
                maximumFordDepth,
                maximumBridgeLoad,
                maxLateralSlope,
                minGroundBearing,
                height,
                width,
                length,
                weight,
                axleLoad,
                hazmat,
                dataPolicy,
                parseAvoidAreas(request.avoidPolygons()),
                maxOffroadRatio,
                maxModeSwitches,
                allowOffroadBypass,
                maximumFordLength,
                maximumFlowVelocity,
                maximumBedSoftness,
                maximumEntrySlope,
                maximumExitSlope,
                maximumWaterRise,
                minimumCrossingWidth,
                safetyMarginDepth,
                safetyMarginWidth);
    }

    MilitaryVehicleType resolveMilitaryVehicleType(String requestedType, String vehicle) {
        if (vehicle.startsWith("military-")) {
            String suffix = vehicle.substring("military-".length());
            if (!"hybrid".equals(suffix)) {
                return MilitaryVehicleType.fromValue(suffix);
            }
        }
        if (requestedType != null && !requestedType.isBlank()) {
            return MilitaryVehicleType.fromValue(requestedType);
        }
        if ("military-hybrid".equals(vehicle)) {
            return MilitaryVehicleType.WHEELED;
        }
        return MilitaryVehicleType.WHEELED;
    }

    private void requireRange(String name, double value, double min, double max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(String.format("%s 需在 %.0f~%.0f 之间", name, min, max));
        }
    }

    private List<Geometry> parseAvoidAreas(JsonNode avoidPolygons) {
        if (avoidPolygons == null || avoidPolygons.isNull()) {
            return List.of();
        }
        try {
            Geometry geometry = new GeometryJSON(9).read(avoidPolygons.toString());
            if (geometry == null || geometry.isEmpty()) {
                throw new IllegalArgumentException("avoid_polygons 为空");
            }
            return List.of(geometry);
        } catch (Exception e) {
            throw new IllegalArgumentException("avoid_polygons 解析失败：" + e.getMessage(), e);
        }
    }

    private VehicleParameters toVehicleParameters(MilitaryRestrictions restrictions) {
        VehicleParameters params = new VehicleParameters();
        params.setHeight(restrictions.heightMeters());
        params.setWidth(restrictions.widthMeters());
        params.setLength(restrictions.lengthMeters());
        params.setWeight(restrictions.weightTons());
        params.setAxleload(restrictions.axleLoadTons());
        params.setGradient(restrictions.maximumGradientPercent());
        params.setFordDepth(restrictions.maximumFordDepthMeters());
        params.setBridgeLoad(restrictions.maximumBridgeLoadTons());
        if (restrictions.hazmat()) {
            params.setLoadCharacteristics(VehicleLoadCharacteristicsFlags.HAZMAT);
        }
        return params;
    }

    /**
     * 按 profile 的路网构建公路信息提供者；profile 未加载或路网缺少对应编码值时抛出参数异常。
     */
    private RoadAccessProvider createRoadAccessProvider(String profileName, double gridInterval,
                                                         MilitaryRestrictions restrictions,
                                                         WaterRuntime waterRuntime,
                                                         double roadWaterSpeedKmh) {
        RoutingProfile profile = RoutingProfileManager.getInstance().getRoutingProfile(profileName);
        if (profile == null) {
            throw new IllegalArgumentException("未加载 profile：" + profileName + "，请确认配置中已启用对应交通工具");
        }
        // EncoderNameEnum.getEncoderName() 返回的是 API 名称（如 driving-military），
        // 需要先转成 GraphHopper 侧的 encoder 名称（如 military）再映射到车辆类型（car）
        EncoderNameEnum encoderNameEnum = profile.getProfileProperties().getEncoderName();
        String encoderName = EncoderNameEnum.getEncoderName(encoderNameEnum.getValue());
        String vehicle = FlagEncoderNames.getGHVehicleName(encoderName);
        HeavyVehicleEdgeFilter militaryFilter = new HeavyVehicleEdgeFilter(
                HeavyVehicleAttributes.HGV,
                toVehicleParameters(restrictions),
                profile.getGraphhopper().getBaseGraph(),
                profile.getGraphhopper().getEncodingManager());
        GeometryAvoidAreasEdgeFilter avoidFilter = new GeometryAvoidAreasEdgeFilter(restrictions.avoidAreas());
        EdgeFilter roadFilter = edge -> militaryFilter.accept(edge) && avoidFilter.accept(edge);
        if (waterRuntime != null) {
            var encodingManager = profile.getGraphhopper().getEncodingManager();
            var speedEncodedValue = encodingManager.hasEncodedValue(VehicleSpeed.key(vehicle))
                    ? encodingManager.getDecimalEncodedValue(VehicleSpeed.key(vehicle)) : null;
            var roadEnvironmentEncodedValue = encodingManager.hasEncodedValue(RoadEnvironment.KEY)
                    ? encodingManager.getEnumEncodedValue(RoadEnvironment.KEY, RoadEnvironment.class) : null;
            RoadWaterCrossingEdgeFilter waterFilter = new RoadWaterCrossingEdgeFilter(
                    waterRuntime.conditionProvider(),
                    waterRuntime.crossingProvider(),
                    restrictions,
                    waterRuntime.observationTime(),
                    Math.max(10, Math.min(100, gridInterval / 2)),
                    roadWaterSpeedKmh,
                    speedEncodedValue,
                    roadEnvironmentEncodedValue);
            roadFilter = edge -> militaryFilter.accept(edge)
                    && avoidFilter.accept(edge)
                    && waterFilter.accept(edge);
        }
        // 吸附容差取网格边长的 0.75 倍（略大于半对角线），保证斜穿网格的公路也能被标记
        return new GraphRoadAccessProvider(
                profile.getGraphhopper(), vehicle, gridInterval * 0.75, roadFilter);
    }

    WaterRuntime createWaterRuntime(WaterModelRequest request) throws IOException {
        return createWaterRuntime(request, 50);
    }

    WaterRuntime createWaterRuntime(WaterModelRequest request, double gridInterval) throws IOException {
        if (request == null || request.domain() == null || request.domain().isBlank()) {
            return null;
        }
        Path root = Paths.get(waterModelRoot).toAbsolutePath().normalize();
        Path domainDir = root.resolve(request.domain().trim()).normalize();
        if (!domainDir.startsWith(root)) {
            throw new IOException("water_model.domain 路径越界");
        }
        Path manifest = domainDir.resolve("manifest.json");
        if (!Files.isRegularFile(manifest)) {
            throw new IOException("水域模型不存在：" + request.domain());
        }
        String surfaceMode = request.waterSurfaceMode() == null
                || request.waterSurfaceMode().isBlank()
                ? "scenario" : request.waterSurfaceMode().trim().toLowerCase();
        if (!"scenario".equals(surfaceMode) && !"raster".equals(surfaceMode)) {
            throw new IOException("暂不支持的 water_model.water_surface_mode：" + surfaceMode
                    + "，当前支持 scenario、raster");
        }
        String scenario = "raster".equals(surfaceMode)
                || request.scenario() == null || request.scenario().isBlank()
                ? "normal" : request.scenario().trim();
        if (!"normal".equals(scenario)
                && !Files.isRegularFile(domainDir.resolve("scenarios").resolve(scenario + ".json"))) {
            throw new IOException("水域场景不存在：" + scenario);
        }
        GeoTiffWaterConditionProvider conditionProvider =
                new GeoTiffWaterConditionProvider(manifest, scenario);
        WaterCrossingProvider crossingProvider = null;
        Path crossings = domainDir.resolve("vectors/water_crossings.geojson");
        if (Files.isRegularFile(crossings)) {
            crossingProvider = new GeoJsonWaterCrossingProvider(
                    crossings, Math.max(25, gridInterval * 0.75));
        }
        Instant time = parseWaterTime(request.observationTime());
        if (time == null) {
            time = conditionProvider.getObservedAt() == null ? Instant.now() : conditionProvider.getObservedAt();
        }
        return new WaterRuntime(
                conditionProvider,
                crossingProvider,
                time,
                request.domain().trim(),
                scenario,
                surfaceMode,
                conditionProvider.getVerticalDatum(),
                conditionProvider.getObservedAt(),
                conditionProvider.getValidUntil(),
                request.dataPolicy() == null || request.dataPolicy().isBlank()
                        ? conditionProvider.getDataPolicy() : request.dataPolicy().trim().toLowerCase());
    }

    private Instant parseWaterTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("water_model.observation_time 需为 ISO-8601 时间");
        }
    }

    record WaterRuntime(
            GeoTiffWaterConditionProvider conditionProvider,
            WaterCrossingProvider crossingProvider,
            Instant observationTime,
            String domain,
            String scenario,
            String surfaceMode,
            String verticalDatum,
            Instant observedAt,
            Instant validUntil,
            String dataPolicy
    ) implements AutoCloseable {
        @Override
        public void close() {
            conditionProvider.close();
        }
    }

    /**
     * 路径总长度（米）。
     */
    private double calcDistance(List<double[]> coordinates) {
        double total = 0;
        for (int i = 1; i < coordinates.size(); i++) {
            double[] prev = coordinates.get(i - 1);
            double[] cur = coordinates.get(i);
            total += DistanceCalcEarth.DIST_EARTH.calcDist(prev[1], prev[0], cur[1], cur[0]);
        }
        return total;
    }

    /**
     * 沿路径等距重采样，避免路径被简化成极少折点时高程剖面过于粗糙。
     * 采样间距不小于 30 米，最多返回 MAX_PROFILE_SAMPLES 个点。
     */
    private List<double[]> resamplePath(List<double[]> coordinates, int maxSamples) {
        int count = coordinates.size();
        if (count < 2) {
            return coordinates;
        }
        double[] cumulative = new double[count];
        for (int i = 1; i < count; i++) {
            cumulative[i] = cumulative[i - 1] + DistanceCalcEarth.DIST_EARTH.calcDist(
                    coordinates.get(i - 1)[1], coordinates.get(i - 1)[0],
                    coordinates.get(i)[1], coordinates.get(i)[0]);
        }
        double total = cumulative[count - 1];
        if (total <= 0) {
            return coordinates;
        }
        int stations = Math.min(maxSamples, Math.max(2, (int) Math.round(total / 30)));
        List<double[]> result = new ArrayList<>(stations);
        int segment = 0;
        for (int k = 0; k < stations; k++) {
            double target = total * k / (stations - 1);
            while (segment < count - 2 && cumulative[segment + 1] < target) {
                segment++;
            }
            double segmentLength = cumulative[segment + 1] - cumulative[segment];
            double ratio = segmentLength > 0 ? (target - cumulative[segment]) / segmentLength : 0;
            double lon = coordinates.get(segment)[0]
                    + (coordinates.get(segment + 1)[0] - coordinates.get(segment)[0]) * ratio;
            double lat = coordinates.get(segment)[1]
                    + (coordinates.get(segment + 1)[1] - coordinates.get(segment)[1]) * ratio;
            result.add(new double[]{lon, lat});
        }
        return result;
    }

    /**
     * 沿路径采样高程，返回高程剖面（最多 128 个采样点），同时统计最大/平均坡度。
     */
    private Map<String, Object> buildElevationProfile(ElevationProvider provider, List<double[]> coordinates) {
        if (provider == null || provider == ElevationProvider.NOOP || coordinates.size() < 2) {
            return null;
        }
        List<double[]> stations = resamplePath(coordinates, MAX_PROFILE_SAMPLES);
        List<Map<String, Object>> samples = new ArrayList<>();
        double total = 0, ascend = 0, descend = 0;
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        double maxSlope = 0, weightedSlope = 0, slopeDistance = 0;
        double prevLat = 0, prevLon = 0, prevEle = Double.NaN;
        for (int i = 0; i < stations.size(); i++) {
            double lon = stations.get(i)[0];
            double lat = stations.get(i)[1];
            double ele = provider.getEle(lat, lon);
            if (Double.isNaN(ele)) {
                continue;
            }
            if (!Double.isNaN(prevEle)) {
                double legDistance = DistanceCalcEarth.DIST_EARTH.calcDist(prevLat, prevLon, lat, lon);
                total += legDistance;
                double diff = ele - prevEle;
                if (diff > 0) {
                    ascend += diff;
                } else {
                    descend -= diff;
                }
                // 相邻采样点间隔过小时坡度噪声较大，只统计有意义的距离
                if (legDistance > 0.5) {
                    double slope = Math.toDegrees(Math.atan(Math.abs(diff) / legDistance));
                    maxSlope = Math.max(maxSlope, slope);
                    weightedSlope += slope * legDistance;
                    slopeDistance += legDistance;
                }
            }
            min = Math.min(min, ele);
            max = Math.max(max, ele);
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("distance", round1(total));
            sample.put("ele", round1(ele));
            // 返回原始 WGS84 坐标，供前端剖面 hover 联动地图
            sample.put("lon", round6(lon));
            sample.put("lat", round6(lat));
            samples.add(sample);
            prevLat = lat;
            prevLon = lon;
            prevEle = ele;
        }
        if (samples.isEmpty()) {
            return null;
        }
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("distance", round1(total));
        profile.put("min", round1(min));
        profile.put("max", round1(max));
        profile.put("ascend", round1(ascend));
        profile.put("descend", round1(descend));
        profile.put("max_slope", round1(maxSlope));
        profile.put("avg_slope", round1(slopeDistance > 0 ? weightedSlope / slopeDistance : 0));
        profile.put("samples", samples);
        return profile;
    }

    /**
     * 沿路径采样水深，并按连续水域切分为涉水段。
     * 该剖面与高程剖面使用相同的重采样点数，便于前端按 sample_index 合并展示。
     */
    private Map<String, Object> buildWaterDepthProfile(WaterDepthProvider provider,
                                                       List<double[]> coordinates) {
        if (provider == null || coordinates.size() < 2) {
            return null;
        }
        List<double[]> stations = resamplePath(coordinates, MAX_PROFILE_SAMPLES);
        List<Map<String, Object>> samples = new ArrayList<>();
        List<Map<String, Object>> crossings = new ArrayList<>();
        Map<String, Object> currentCrossing = null;
        Map<String, Object> maxDepthPoint = null;
        double total = 0;
        double waterDistance = 0;
        double maxDepth = 0;
        double minDepth = Double.MAX_VALUE;
        Double previousDepth = null;

        for (int i = 0; i < stations.size(); i++) {
            double lon = stations.get(i)[0];
            double lat = stations.get(i)[1];
            double legDistance = 0;
            if (i > 0) {
                legDistance = DistanceCalcEarth.DIST_EARTH.calcDist(
                        stations.get(i - 1)[1], stations.get(i - 1)[0], lat, lon);
                total += legDistance;
            }
            Double depth = provider.getWaterDepth(lat, lon);
            if (depth == null || depth <= 0 || depth.isNaN()) {
                currentCrossing = null;
                previousDepth = null;
                continue;
            }

            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("sample_index", i);
            sample.put("distance", round1(total));
            sample.put("water_depth", round1(depth));
            sample.put("lon", round6(lon));
            sample.put("lat", round6(lat));
            samples.add(sample);
            maxDepth = Math.max(maxDepth, depth);
            minDepth = Math.min(minDepth, depth);
            if (maxDepthPoint == null
                    || ((Number) maxDepthPoint.get("water_depth")).doubleValue() < depth) {
                maxDepthPoint = sample;
            }
            if (previousDepth != null) {
                waterDistance += legDistance;
            }

            if (currentCrossing == null) {
                currentCrossing = new LinkedHashMap<>();
                currentCrossing.put("start_distance", round1(total));
                currentCrossing.put("max_depth", round1(depth));
                currentCrossing.put("max_depth_sample", sample);
                currentCrossing.put("points", new ArrayList<Map<String, Object>>());
                crossings.add(currentCrossing);
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> points =
                    (List<Map<String, Object>>) currentCrossing.get("points");
            points.add(sample);
            currentCrossing.put("end_distance", round1(total));
            double crossingStart = ((Number) currentCrossing.get("start_distance")).doubleValue();
            currentCrossing.put("distance", round1(Math.max(0, total - crossingStart)));
            if (((Number) currentCrossing.get("max_depth")).doubleValue() < depth) {
                currentCrossing.put("max_depth", round1(depth));
                currentCrossing.put("max_depth_sample", sample);
            }
            previousDepth = depth;
        }

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("available", !samples.isEmpty());
        putIfNotNull(profile, "source", provider.getSource());
        putIfNotNull(profile, "vertical_datum", provider.getVerticalDatum());
        putIfNotNull(profile, "attribution", provider.getAttribution());
        putIfNotNull(profile, "note", provider.getNote());
        if (provider.getResolutionMeters() != null) {
            profile.put("resolution_m", round1(provider.getResolutionMeters()));
        }
        profile.put("distance", round1(total));
        profile.put("water_distance", round1(waterDistance));
        profile.put("crossings_count", crossings.size());
        profile.put("max_depth", samples.isEmpty() ? null : round1(maxDepth));
        profile.put("min_depth", samples.isEmpty() ? null : round1(minDepth));
        if (maxDepthPoint != null) {
            profile.put("max_depth_point", maxDepthPoint);
        }
        profile.put("crossings", crossings);
        profile.put("samples", samples);
        return profile;
    }

    /**
     * 将水深采样值合并到高程采样点，前端 hover 时可同时显示海拔和水深。
     */
    private void mergeWaterDepthIntoSamples(Map<String, Object> elevation,
                                            Map<String, Object> waterDepth) {
        if (elevation == null || waterDepth == null) {
            return;
        }
        Object elevationSamples = elevation.get("samples");
        Object waterDepthSamples = waterDepth.get("samples");
        if (!(elevationSamples instanceof List<?>) || !(waterDepthSamples instanceof List<?>)) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> elevationItems = (List<Map<String, Object>>) elevationSamples;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> waterDepthItems = (List<Map<String, Object>>) waterDepthSamples;
        for (Map<String, Object> item : waterDepthItems) {
            Object sampleIndex = item.get("sample_index");
            if (!(sampleIndex instanceof Number)
                    || ((Number) sampleIndex).intValue() < 0
                    || ((Number) sampleIndex).intValue() >= elevationItems.size()) {
                continue;
            }
            elevationItems.get(((Number) sampleIndex).intValue())
                    .put("water_depth", item.get("water_depth"));
        }
    }

    private Map<String, Object> buildDynamicWaterProfile(WaterRuntime runtime,
                                                         List<double[]> coordinates) {
        if (runtime == null || coordinates.size() < 2) {
            return null;
        }
        List<double[]> stations = resamplePath(coordinates, MAX_PROFILE_SAMPLES);
        List<Map<String, Object>> samples = new ArrayList<>();
        double total = 0;
        double waterDistance = 0;
        double maxDepth = 0;
        double maxFlow = 0;
        double minBearing = Double.MAX_VALUE;
        double maxRise = 0;
        Double previousDepth = null;
        for (int i = 0; i < stations.size(); i++) {
            double lon = stations.get(i)[0];
            double lat = stations.get(i)[1];
            double legDistance = 0;
            if (i > 0) {
                legDistance = DistanceCalcEarth.DIST_EARTH.calcDist(
                        stations.get(i - 1)[1], stations.get(i - 1)[0], lat, lon);
                total += legDistance;
            }
            com.graphhopper.offroad.WaterCondition condition =
                    runtime.conditionProvider().getCondition(lat, lon, runtime.observationTime());
            if (condition == null || !condition.hasWater()) {
                previousDepth = null;
                continue;
            }
            if (previousDepth != null) {
                waterDistance += legDistance;
            }
            previousDepth = condition.waterDepthMeters();
            maxDepth = Math.max(maxDepth, condition.waterDepthMeters());
            if (condition.flowVelocityMps() != null) {
                maxFlow = Math.max(maxFlow, condition.flowVelocityMps());
            }
            if (condition.bedBearingKpa() != null) {
                minBearing = Math.min(minBearing, condition.bedBearingKpa());
            }
            if (condition.waterRiseMetersPerHour() != null) {
                maxRise = Math.max(maxRise, condition.waterRiseMetersPerHour());
            }
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("sample_index", i);
            sample.put("distance", round1(total));
            sample.put("bed_elevation_m", nullableRound2(condition.bedElevationMeters()));
            sample.put("water_surface_m", nullableRound2(condition.waterSurfaceMeters()));
            sample.put("water_depth_m", nullableRound2(condition.waterDepthMeters()));
            sample.put("flow_mps", nullableRound2(condition.flowVelocityMps()));
            sample.put("bed_bearing_kpa", nullableRound1(condition.bedBearingKpa()));
            sample.put("softness", nullableRound2(condition.softness()));
            sample.put("water_rise_m_per_h", nullableRound2(condition.waterRiseMetersPerHour()));
            sample.put("lon", round6(lon));
            sample.put("lat", round6(lat));
            samples.add(sample);
        }
        if (samples.isEmpty()) {
            return null;
        }
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("available", true);
        profile.put("distance", round1(total));
        profile.put("water_distance", round1(waterDistance));
        profile.put("max_depth", round2(maxDepth));
        profile.put("max_flow_mps", round2(maxFlow));
        profile.put("min_bed_bearing_kpa",
                minBearing == Double.MAX_VALUE ? null : round1(minBearing));
        profile.put("max_water_rise_m_per_h", round2(maxRise));
        profile.put("samples", samples);
        return profile;
    }

    private void mergeDynamicWaterIntoSamples(Map<String, Object> elevation,
                                              Map<String, Object> dynamicWater) {
        if (elevation == null || dynamicWater == null) {
            return;
        }
        Object elevationSamples = elevation.get("samples");
        Object waterSamples = dynamicWater.get("samples");
        if (!(elevationSamples instanceof List<?>) || !(waterSamples instanceof List<?>)) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> elevationItems = (List<Map<String, Object>>) elevationSamples;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> waterItems = (List<Map<String, Object>>) waterSamples;
        for (Map<String, Object> item : waterItems) {
            Object sampleIndex = item.get("sample_index");
            if (!(sampleIndex instanceof Number)
                    || ((Number) sampleIndex).intValue() < 0
                    || ((Number) sampleIndex).intValue() >= elevationItems.size()) {
                continue;
            }
            Map<String, Object> target = elevationItems.get(((Number) sampleIndex).intValue());
            target.put("water_depth", item.get("water_depth_m"));
            target.put("flow_mps", item.get("flow_mps"));
            target.put("bed_bearing_kpa", item.get("bed_bearing_kpa"));
            target.put("softness", item.get("softness"));
        }
    }

    private void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private double round1(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private double round6(double value) {
        return Math.round(value * 1_000_000) / 1_000_000.0;
    }

    private ElevationProvider resolveElevationProvider() {
        try {
            List<RoutingProfile> profiles = RoutingProfileManager.getInstance().getUniqueProfiles();
            if (!profiles.isEmpty()) {
                ElevationProvider profileProvider = profiles.get(0).getGraphhopper().getElevationProvider();
                // 路网图为 3D 时直接复用其高程数据源
                if (profileProvider != null && profileProvider != ElevationProvider.NOOP) {
                    return profileProvider;
                }
            }
        } catch (UnsupportedOperationException ignored) {
            // RoutingProfileManager 未初始化时使用独立配置的高程数据源
        }
        return getElevationProvider();
    }

    /**
     * 越野路径不需要把高程写入路网图，因此按 ors.engine.elevation 单独创建并缓存数据源。
     */
    private ElevationProvider getElevationProvider() {
        ElevationProvider provider = elevationProvider;
        if (provider == null) {
            synchronized (this) {
                provider = elevationProvider;
                if (provider == null) {
                    provider = GRGraphHopperConfig.createElevationProvider(apiEngineProperties.getElevation());
                    elevationProvider = provider;
                }
            }
        }
        return provider;
    }

    public record OffRoadRequest(List<List<Double>> coordinates,
                                 @JsonProperty("grid_interval") Double gridInterval,
                                 @JsonProperty("max_slope") Double maxSlope,
                                 @JsonProperty("vehicle") String vehicle,
                                 @JsonProperty("hybrid") Boolean hybrid,
                                 @JsonProperty("profile") String profile,
                                 @JsonProperty("offroad_speed_kmh") Double offroadSpeedKmh,
                                 @JsonProperty("offroad_penalty") Double offroadPenalty,
                                 @JsonProperty("strategy") String strategy,
                                 @JsonProperty("military_type") String militaryType,
                                 @JsonProperty("maximum_ford_depth") Double maximumFordDepth,
                                 @JsonProperty("restrictions") RestrictionsRequest restrictions,
                                 @JsonProperty("hybrid_constraints") HybridConstraintsRequest hybridConstraints,
                                 @JsonProperty("water_model") WaterModelRequest waterModel,
                                 @JsonProperty("avoid_polygons") JsonNode avoidPolygons,
                                 @JsonProperty("data_policy") String dataPolicy) {
    }

    public record RestrictionsRequest(
            @JsonProperty("maximum_gradient") Double maximumGradient,
            @JsonProperty("maximum_ford_depth") Double maximumFordDepth,
            @JsonProperty("maximum_bridge_load") Double maximumBridgeLoad,
            @JsonProperty("max_lateral_slope") Double maxLateralSlope,
            @JsonProperty("min_ground_bearing_kpa") Double minGroundBearingKpa,
            @JsonProperty("height") Double height,
            @JsonProperty("width") Double width,
            @JsonProperty("length") Double length,
            @JsonProperty("weight") Double weight,
            @JsonProperty("axleload") Double axleLoad,
            @JsonProperty("maximum_ford_length") Double maximumFordLength,
            @JsonProperty("maximum_flow_velocity_mps") Double maximumFlowVelocityMps,
            @JsonProperty("maximum_bed_softness") Double maximumBedSoftness,
            @JsonProperty("maximum_entry_slope") Double maximumEntrySlope,
            @JsonProperty("maximum_exit_slope") Double maximumExitSlope,
            @JsonProperty("maximum_water_rise_m_per_h") Double maximumWaterRiseMPerH,
            @JsonProperty("minimum_crossing_width_m") Double minimumCrossingWidthM,
            @JsonProperty("safety_margin_depth_m") Double safetyMarginDepthM,
            @JsonProperty("safety_margin_width_m") Double safetyMarginWidthM,
            @JsonProperty("hazmat") Boolean hazmat,
            @JsonProperty("data_policy") String dataPolicy
    ) {
    }

    public record HybridConstraintsRequest(
            @JsonProperty("max_offroad_ratio") Double maxOffroadRatio,
            @JsonProperty("max_mode_switches") Integer maxModeSwitches,
            @JsonProperty("allow_offroad_bypass") Boolean allowOffroadBypass
    ) {
    }

    public record WaterModelRequest(
            @JsonProperty("domain") String domain,
            @JsonProperty("scenario") String scenario,
            @JsonProperty("observation_time") String observationTime,
            @JsonProperty("water_surface_mode") String waterSurfaceMode,
            @JsonProperty("data_policy") String dataPolicy
    ) {
        public WaterModelRequest(String domain, String scenario, String observationTime) {
            this(domain, scenario, observationTime, null, null);
        }
    }
}
