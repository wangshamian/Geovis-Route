package org.heigit.geovisroute.api.buildsource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.log4j.Logger;
import org.heigit.geovisroute.api.services.GraphService;
import org.heigit.geovisroute.common.EncoderNameEnum;
import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.config.profile.BuildProperties;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.heigit.geovisroute.config.profile.CustomRoadSourceProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.heigit.geovisroute.routing.RoutingProfile;
import org.heigit.geovisroute.routing.RoutingProfileManager;
import org.heigit.geovisroute.routing.GraphUpdateLock;
import org.heigit.geovisroute.routing.RoutingProfileManagerStatus;
import org.heigit.geovisroute.routing.graphhopper.extensions.CustomRoadNetworkImporter;
import org.heigit.geovisroute.routing.graphhopper.extensions.GRGraphHopper;
import org.heigit.geovisroute.routing.graphhopper.extensions.RoadSourceFormat;
import org.heigit.geovisroute.routing.graphhopper.extensions.RoadSourceStats;
import org.heigit.geovisroute.routing.graphhopper.extensions.RoadSourceData;
import org.heigit.geovisroute.routing.graphhopper.extensions.UnifiedRoadSourceReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class BuildSourceService {
    private static final Logger LOGGER = Logger.getLogger(BuildSourceService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final List<String> PROFILE_ORDER = List.of(
            "driving-car",
            "driving-hgv",
            "driving-military",
            "cycling-regular",
            "cycling-mountain",
            "cycling-road",
            "cycling-electric",
            "foot-walking",
            "foot-hiking",
            "wheelchair",
            "public-transport");

    private final EngineProperties engineProperties;
    private final GraphService graphService;
    private final Path storeDirectory;
    private final Path planFile;
    private final Path managedSourcesFile;
    private final ExecutorService buildExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "build-source-manager");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean building = new AtomicBoolean(false);
    private volatile BuildSourcePlan plan;
    private volatile boolean startupPlanApplied;
    private List<ManagedBuildDataSource> managedSources = new ArrayList<>();

    public BuildSourceService(EngineProperties engineProperties,
                              GraphService graphService,
                              @Value("${ors.engine.build_source_store_dir:./build-sources}")
                              String storeDirectory) {
        this.engineProperties = engineProperties;
        this.graphService = graphService;
        this.storeDirectory = Path.of(storeDirectory).toAbsolutePath().normalize();
        this.planFile = this.storeDirectory.resolve("plan.json");
        this.managedSourcesFile = this.storeDirectory.resolve("managed-sources.json");
    }

    @PostConstruct
    public void initialize() {
        plan = readPlan();
        boolean managedFileExists = Files.isRegularFile(managedSourcesFile);
        managedSources = readManagedSources();
        if (!managedFileExists && plan.getStatus() != null
                && "READY".equals(plan.getStatus().getState())
                && !plan.getSources().isEmpty()) {
            managedSources.add(createManagedDataSource(plan));
            persistManagedSources();
        }
    }

    public synchronized BuildSourcePlan getPlan() {
        return plan == null ? readPlan() : plan.copy();
    }

    public List<String> getAvailableProfiles() {
        List<String> profiles = new ArrayList<>(PROFILE_ORDER);
        engineProperties.getInitializedActiveProfiles().keySet().stream()
                .filter(profile -> !profiles.contains(profile))
                .forEach(profiles::add);
        return profiles;
    }

    public synchronized List<ManagedBuildDataSource> getManagedSources() {
        return managedSources.stream()
                .sorted((left, right) -> String.valueOf(right.getCreatedAt())
                        .compareTo(String.valueOf(left.getCreatedAt())))
                .map(ManagedBuildDataSource::copy)
                .toList();
    }

    public synchronized boolean deleteManagedSource(String id) {
        boolean removed = managedSources.removeIf(source -> java.util.Objects.equals(source.getId(), id));
        if (removed) {
            persistManagedSources();
        }
        return removed;
    }

    synchronized void recordSuccessfulBuild(BuildSourcePlan completedPlan) {
        managedSources.add(createManagedDataSource(completedPlan));
        persistManagedSources();

        BuildSourcePlan clearedPlan = completedPlan.copy();
        clearedPlan.setSources(new ArrayList<>());
        clearedPlan.setUpdatedAt(Instant.now().toString());
        if (clearedPlan.getStatus() != null) {
            clearedPlan.getStatus().setMessage("建图完成，建图数据源已清空");
        }
        persist(clearedPlan);
        plan = clearedPlan.copy();
    }

    public BuildUploadResult storeUpload(String role, List<MultipartFile> uploads) {
        if (uploads == null || uploads.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        String normalizedRole = role == null ? "data" : role.trim().toLowerCase(Locale.ROOT);
        if (!List.of("data", "nodes", "turn_restrictions").contains(normalizedRole)) {
            throw new IllegalArgumentException("不支持的上传角色: " + role);
        }
        Path uploadDirectory = storeDirectory.resolve("uploads")
                .resolve(UUID.randomUUID().toString());
        try {
            Files.createDirectories(uploadDirectory);
            List<String> storedFiles = new ArrayList<>();
            for (MultipartFile upload : uploads) {
                if (upload == null || upload.isEmpty() || upload.getOriginalFilename() == null) {
                    continue;
                }
                String filename = sanitizeFilename(upload.getOriginalFilename());
                Path target = uploadDirectory.resolve(filename).normalize();
                if (!target.startsWith(uploadDirectory)) {
                    throw new IllegalArgumentException("非法上传文件名: " + filename);
                }
                Files.copy(upload.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING);
                storedFiles.add(target.toString());
            }
            if (storedFiles.isEmpty()) {
                throw new IllegalArgumentException("上传文件为空");
            }
            String primary = selectUploadedFile(normalizedRole, storedFiles);
            return new BuildUploadResult(
                    "data".equals(normalizedRole) ? primary : null,
                    "nodes".equals(normalizedRole) ? primary : null,
                    "turn_restrictions".equals(normalizedRole) ? primary : null,
                    storedFiles,
                    inferFormat(Path.of(primary)));
        } catch (IOException e) {
            throw new IllegalStateException("保存上传文件失败", e);
        }
    }

    public synchronized BuildSourcePlan savePlan(BuildSourcePlan incoming) {
        if (building.get()) {
            throw new IllegalStateException("建图正在进行，暂不能修改数据源");
        }
        BuildSourcePlan normalized = normalize(incoming);
        BuildSourceValidation validation = validate(normalized);
        if (!validation.isValid()) {
            throw new IllegalArgumentException(firstErrorMessage(validation));
        }
        normalized.setUpdatedAt(Instant.now().toString());
        BuildSourceStatus status = new BuildSourceStatus();
        status.setState("IDLE");
        status.setMessage("配置已保存，等待建图");
        normalized.setStatus(status);
        persist(normalized);
        plan = normalized.copy();
        return plan.copy();
    }

    public BuildSourceValidation validate(BuildSourcePlan incoming) {
        BuildSourcePlan candidate = normalize(incoming);
        List<BuildSourceValidation.Issue> warnings = new ArrayList<>();
        List<BuildSourceValidation.Issue> errors = new ArrayList<>();
        if (candidate.getProfiles().isEmpty()) {
            errors.add(new BuildSourceValidation.Issue(null, "至少选择一个 Profile"));
        }
        candidate.getProfiles().stream()
                .filter(profile -> !PROFILE_ORDER.contains(profile))
                .forEach(profile -> errors.add(new BuildSourceValidation.Issue(
                        null, "Profile 不在 gr-config.yml 的 Profile 清单中: " + profile)));
        candidate.getProfiles().stream()
                .filter(profile -> !engineProperties.getProfiles().containsKey(profile))
                .filter(profile -> !"public-transport".equals(profile))
                .forEach(profile -> warnings.add(new BuildSourceValidation.Issue(
                        null, "Profile 尚未在服务配置中启用，建图时会按 profile_default 动态启用: " + profile)));
        if (candidate.getProfiles().contains("public-transport")) {
            ProfileProperties publicTransport = engineProperties.getProfiles().get("public-transport");
            Path gtfsFile = publicTransport == null || publicTransport.getBuild() == null
                    ? null : publicTransport.getBuild().getGtfsFile();
            if (gtfsFile == null || !Files.exists(gtfsFile)) {
                errors.add(new BuildSourceValidation.Issue(
                        null, "public-transport 需要有效的 GTFS 数据，请先配置 public-transport.build.gtfs_file"));
            }
        }

        List<BuildDataSourceProperties> enabledSources = candidate.getSources().stream()
                .filter(BuildDataSourceProperties::isEnabled)
                .toList();
        if (enabledSources.isEmpty()) {
            errors.add(new BuildSourceValidation.Issue(null, "至少启用一个建图数据源"));
        }
        for (BuildDataSourceProperties source : enabledSources) {
            validateSource(source, warnings, errors);
        }
        return new BuildSourceValidation(warnings, errors);
    }

    public Map<String, Object> preview(BuildSourcePlan incoming) {
        BuildSourcePlan candidate = normalize(incoming);
        BuildSourceValidation validation = validate(candidate);
        BuildDataSourceProperties nativeOsmSource = findNativeOsmSource(candidate.getSources());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("validation", validation);
        body.put("graphPreviewAvailable", RoutingProfileManagerStatus.isReady());
        body.put("note", "Overlay 匹配结果基于当前已加载图，不包含同一计划中尚未建图的数据源。");

        List<Map<String, Object>> previews = new ArrayList<>();
        for (BuildDataSourceProperties source : candidate.getSources()) {
            if (!source.isEnabled()) {
                continue;
            }
            Map<String, Object> preview = new LinkedHashMap<>();
            preview.put("sourceId", source.getId());
            preview.put("name", source.getName());
            preview.put("mode", source.getMode());
            preview.put("format", source.getFormat());

            if (source == nativeOsmSource) {
                preview.put("nativeOsmImport", true);
                preview.put("warning",
                        "OSM 将作为基础路网由 GraphHopper 原生流式导入，此处不读取整个文件");
                previews.add(preview);
                continue;
            }

            CustomRoadNetworkProperties config = toImporterConfig(source);
            RoadSourceData data = null;
            try {
                data = new UnifiedRoadSourceReader().read(config);
                RoadSourceStats stats = data.stats();
                preview.put("featureCount", stats.featureCount());
                preview.put("segmentCount", stats.segmentCount());
                preview.put("lengthMeters", stats.lengthMeters());
                preview.put("invalidCoordinateCount", stats.invalidCoordinateCount());
                if (!data.warnings().isEmpty()) {
                    preview.put("warnings", data.warnings());
                }
                if (stats.segmentCount() == 0) {
                    validation.getErrors().add(new BuildSourceValidation.Issue(
                            source.getId(), "来源中没有可导入的线状道路几何"));
                }
                if (stats.invalidCoordinateCount() > 0) {
                    validation.getErrors().add(new BuildSourceValidation.Issue(
                            source.getId(), "来源包含 " + stats.invalidCoordinateCount() + " 个非法坐标"));
                }
            } catch (IOException | RuntimeException e) {
                preview.put("warning", "来源预检失败: " + e.getMessage());
                validation.getErrors().add(new BuildSourceValidation.Issue(
                        source.getId(), "来源预检失败: " + e.getMessage()));
            }

            if (data != null && "overlay".equals(source.getMode())
                    && RoutingProfileManagerStatus.isReady()) {
                List<Map<String, Object>> profilePreviews = new ArrayList<>();
                for (String profileName : candidate.getProfiles()) {
                    Map<String, Object> profilePreview = new LinkedHashMap<>();
                    profilePreview.put("profile", profileName);
                    try {
                        RoutingProfile routingProfile =
                                RoutingProfileManager.getInstance().getRoutingProfile(profileName);
                        if (routingProfile == null) {
                            profilePreview.put("warning", "Profile 尚未加载");
                        } else {
                            GRGraphHopper graphHopper = routingProfile.getGraphhopper();
                            CustomRoadNetworkImporter.OverlayPreview overlayPreview =
                                    new CustomRoadNetworkImporter(
                                            graphHopper.getBaseGraph(),
                                            graphHopper.getEncodingManager(),
                                            graphHopper.getOSMParsers())
                                            .previewOverlay(config, data);
                            profilePreview.put("applicable", overlayPreview.isApplicable());
                            profilePreview.put("featureCount", overlayPreview.getFeatureCount());
                            profilePreview.put("matchedFeatures", overlayPreview.getMatchedFeatures());
                            profilePreview.put("matchedEdges", overlayPreview.getMatchedEdges());
                            profilePreview.put("unmatchedFeatures", overlayPreview.getUnmatchedFeatures());
                            profilePreview.put("ambiguousFeatures", overlayPreview.getAmbiguousFeatures());
                            if (overlayPreview.getWarning() != null) {
                                profilePreview.put("warning", overlayPreview.getWarning());
                            }
                        }
                    } catch (RuntimeException e) {
                        profilePreview.put("warning", e.getMessage());
                    }
                    profilePreviews.add(profilePreview);
                }
                preview.put("profiles", profilePreviews);
            }
            previews.add(preview);
        }
        body.put("sources", previews);
        return body;
    }

    private CustomRoadNetworkProperties toImporterConfig(BuildDataSourceProperties source) {
        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setFile(source.getFile() == null ? null : absolutePath(source.getFile()).toString());
        config.setFormat(source.getFormat());
        config.setLayer(source.getLayer());
        config.setNodesFile(source.getNodesFile());
        config.setTurnRestrictionsFile(source.getTurnRestrictionsFile());
        config.setDelimiter(source.getDelimiter());
        config.setCharset(source.getCharset());
        config.setFromNodeColumn(source.getFromNodeColumn());
        config.setToNodeColumn(source.getToNodeColumn());
        config.setGeometryColumn(source.getGeometryColumn());
        config.setNodeIdColumn(source.getNodeIdColumn());
        config.setLongitudeColumn(source.getLongitudeColumn());
        config.setLatitudeColumn(source.getLatitudeColumn());
        config.setMode(source.getMode());
        config.setSnapRadius(source.getSnapRadius());
        config.setEndpointSnapTolerance(source.getEndpointSnapTolerance());
        config.setIntersectionTolerance(source.getIntersectionTolerance());
        config.setSplitIntersections(source.getSplitIntersections());
        config.setMatchTolerance(source.getMatchTolerance());
        config.setMatchStrategy(source.getMatchStrategy());
        config.setStableIdColumn(source.getStableIdColumn());
        config.setMinMatchCoverage(source.getMinMatchCoverage());
        config.setOnUnmatched(source.getOnUnmatched());
        config.setOnAmbiguous(source.getOnAmbiguous());
        config.setMissingValuePolicy(source.getMissingValuePolicy());
        if (source.getOverlayTags() != null) {
            config.setOverlayTags(new ArrayList<>(source.getOverlayTags()));
        }
        config.setRoadClassColumn(source.getRoadClassColumn());
        config.setSpeedColumn(source.getSpeedColumn());
        config.setDirectionColumn(source.getDirectionColumn());
        config.setAccessColumn(source.getAccessColumn());
        config.setNameColumn(source.getNameColumn());
        if (source.getTags() != null) {
            config.setTags(new LinkedHashMap<>(source.getTags()));
        }
        if (source.getPropertyMapping() != null) {
            config.setPropertyMapping(new LinkedHashMap<>(source.getPropertyMapping()));
        }
        return config;
    }

    public synchronized BuildSourceStatus startBuild() {
        if (!building.compareAndSet(false, true)) {
            throw new IllegalStateException("已有建图任务正在运行");
        }
        BuildSourcePlan candidate = normalize(getPlan());
        BuildSourceValidation validation = validate(candidate);
        if (!validation.isValid()) {
            building.set(false);
            throw new IllegalArgumentException(firstErrorMessage(validation));
        }
        if (!RoutingProfileManagerStatus.isReady()) {
            building.set(false);
            throw new IllegalStateException("路由引擎尚未初始化完成");
        }

        candidate.setStatus(buildingStatus());
        persist(candidate);
        plan = candidate.copy();
        buildExecutor.submit(() -> runBuild(candidate));
        return plan.getStatus().copy();
    }

    public void applySavedPlanAtStartup() {
        BuildSourcePlan saved = getPlan();
        if (saved.getSources().isEmpty()) {
            return;
        }
        BuildSourceValidation validation = validate(saved);
        if (!validation.isValid()) {
            LOGGER.warn("忽略无效建图数据源计划: " + firstErrorMessage(validation));
            return;
        }
        applyPlan(saved);
        startupPlanApplied = true;
        LOGGER.info("已应用建图数据源计划，Profile=" + saved.getProfiles()
                + "，来源=" + saved.getSources().size());
    }

    public synchronized void completeStartupBuildIfNeeded() {
        if (!startupPlanApplied) {
            return;
        }
        startupPlanApplied = false;

        BuildSourcePlan completed = getPlan();
        if (completed.getSources().isEmpty()) {
            return;
        }
        BuildSourceStatus status = new BuildSourceStatus();
        status.setState("READY");
        status.setMessage("建图完成");
        status.setStartedAt(completed.getStatus() == null
                ? null : completed.getStatus().getStartedAt());
        status.setFinishedAt(Instant.now().toString());
        completed.setStatus(status);
        completed.setUpdatedAt(Instant.now().toString());
        persist(completed);
        plan = completed.copy();

        try {
            recordSuccessfulBuild(completed);
        } catch (Exception e) {
            LOGGER.warn("建图成功，但写入数据源管理记录失败: " + e.getMessage());
        }
    }

    private void runBuild(BuildSourcePlan candidate) {
        boolean locked = false;
        try {
            locked = GraphUpdateLock.tryWriteLock(60, TimeUnit.SECONDS);
            if (!locked) {
                fail(candidate, "无法获取图更新写锁，请稍后重试");
                return;
            }
            graphService.setIsActivatingGraphs(true);
            applyPlan(candidate);
            graphService.rebuildGraphs("build-sources", true);

            BuildSourceStatus status = plan.getStatus().copy();
            status.setState("READY");
            status.setMessage("建图完成");
            status.setFinishedAt(Instant.now().toString());
            candidate.setStatus(status);
            persist(candidate);
            plan = candidate.copy();
            try {
                recordSuccessfulBuild(candidate);
            } catch (Exception e) {
                LOGGER.warn("建图成功，但写入数据源管理记录失败: " + e.getMessage());
            }
        } catch (Exception e) {
            LOGGER.error("建图数据源任务失败", e);
            fail(candidate, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            graphService.setIsActivatingGraphs(false);
            building.set(false);
            if (locked) {
                GraphUpdateLock.unlockWrite();
            }
        }
    }

    private synchronized void fail(BuildSourcePlan candidate, String message) {
        BuildSourceStatus status = new BuildSourceStatus();
        status.setState("FAILED");
        status.setMessage(message);
        status.setStartedAt(candidate.getStatus() == null ? null : candidate.getStatus().getStartedAt());
        status.setFinishedAt(Instant.now().toString());
        candidate.setStatus(status);
        persist(candidate);
        plan = candidate.copy();
    }

    private BuildSourceStatus buildingStatus() {
        BuildSourceStatus status = new BuildSourceStatus();
        status.setState("BUILDING");
        status.setMessage("正在写入图并重建位置索引、CH/Core 等预处理");
        status.setStartedAt(Instant.now().toString());
        return status;
    }

    private void applyPlan(BuildSourcePlan saved) {
        saved = normalize(saved);
        BuildSourceValidation validation = validate(saved);
        if (!validation.isValid()) {
            throw new IllegalArgumentException(firstErrorMessage(validation));
        }

        Set<String> selectedProfiles = new HashSet<>(saved.getProfiles());
        if (engineProperties.getProfileDefault() != null
                && engineProperties.getProfileDefault().getBuild() != null) {
            engineProperties.getProfileDefault().getBuild().setSourceFile(null);
        }
        engineProperties.getProfiles().forEach((profileName, profile) -> {
            if (profile != null && !selectedProfiles.contains(profileName)) {
                profile.setEnabled(false);
            }
        });

        BuildDataSourceProperties nativeOsmSource = findNativeOsmSource(saved.getSources());
        Path nativeOsmFile = nativeOsmSource == null
                ? null : absolutePath(nativeOsmSource.getFile());
        if (nativeOsmFile != null) {
            LOGGER.info("OSM 基础路网将使用 GraphHopper 原生流式导入: " + nativeOsmFile);
        }

        List<CustomRoadSourceProperties> buildSources = saved.getSources().stream()
                .filter(BuildDataSourceProperties::isEnabled)
                .filter(source -> source != nativeOsmSource)
                .map(this::toCustomRoadSource)
                .toList();

        for (String profileName : saved.getProfiles()) {
            ProfileProperties profile = engineProperties.getProfiles().get(profileName);
            if (profile == null) {
                profile = new ProfileProperties();
                profile.setProfileName(profileName);
                profile.setEnabled(true);
                profile.setEncoderName(findEncoderName(profileName));
                engineProperties.getProfiles().put(profileName, profile);
            } else {
                profile.setEnabled(true);
            }
            BuildProperties build = profile.getBuild();
            if (build == null) {
                build = new BuildProperties();
                profile.setBuild(build);
            }
            build.setSourceFile(nativeOsmFile);
            if (buildSources.isEmpty() && nativeOsmFile == null) {
                build.setCustomRoads(null);
            } else {
                CustomRoadNetworkProperties customRoads = new CustomRoadNetworkProperties();
                customRoads.setReplayStorage(false);
                customRoads.setStorageDir(storeDirectory.resolve("runtime-roads").toString());
                customRoads.setSources(new ArrayList<>(buildSources));
                build.setCustomRoads(customRoads);
            }
        }
    }

    private BuildDataSourceProperties findNativeOsmSource(List<BuildDataSourceProperties> sources) {
        return sources.stream()
                .filter(BuildDataSourceProperties::isEnabled)
                .filter(source -> RoadSourceFormat.OSM.equals(source.getFormat()))
                .filter(source -> "add".equals(normalizeChoice(source.getMode(), "add")))
                .filter(source -> source.getTurnRestrictionsFile() == null
                        || source.getTurnRestrictionsFile().isBlank())
                .findFirst()
                .orElse(null);
    }

    private CustomRoadSourceProperties toCustomRoadSource(BuildDataSourceProperties source) {
        CustomRoadSourceProperties config = new CustomRoadSourceProperties();
        config.setFile(absolutePath(source.getFile()).toString());
        config.setFormat(source.getFormat());
        config.setLayer(source.getLayer());
        config.setNodesFile(source.getNodesFile() == null || source.getNodesFile().isBlank()
                ? null : absolutePath(source.getNodesFile()).toString());
        config.setTurnRestrictionsFile(source.getTurnRestrictionsFile() == null
                || source.getTurnRestrictionsFile().isBlank()
                ? null : absolutePath(source.getTurnRestrictionsFile()).toString());
        config.setDelimiter(source.getDelimiter());
        config.setCharset(source.getCharset());
        config.setFromNodeColumn(source.getFromNodeColumn());
        config.setToNodeColumn(source.getToNodeColumn());
        config.setGeometryColumn(source.getGeometryColumn());
        config.setNodeIdColumn(source.getNodeIdColumn());
        config.setLongitudeColumn(source.getLongitudeColumn());
        config.setLatitudeColumn(source.getLatitudeColumn());
        config.setMode(source.getMode());
        config.setSnapRadius(source.getSnapRadius());
        config.setEndpointSnapTolerance(source.getEndpointSnapTolerance());
        config.setIntersectionTolerance(source.getIntersectionTolerance());
        config.setSplitIntersections(source.getSplitIntersections());
        config.setMatchTolerance(source.getMatchTolerance());
        config.setMatchStrategy(source.getMatchStrategy());
        config.setStableIdColumn(source.getStableIdColumn());
        config.setMinMatchCoverage(source.getMinMatchCoverage());
        config.setOnUnmatched(source.getOnUnmatched());
        config.setOnAmbiguous(source.getOnAmbiguous());
        config.setMissingValuePolicy(source.getMissingValuePolicy());
        if (source.getOverlayTags() != null) {
            config.setOverlayTags(new ArrayList<>(source.getOverlayTags()));
        }
        config.setRoadClassColumn(source.getRoadClassColumn());
        config.setSpeedColumn(source.getSpeedColumn());
        config.setDirectionColumn(source.getDirectionColumn());
        config.setAccessColumn(source.getAccessColumn());
        config.setNameColumn(source.getNameColumn());
        if (source.getTags() != null) {
            config.setTags(new LinkedHashMap<>(source.getTags()));
        }
        if (source.getPropertyMapping() != null) {
            config.setPropertyMapping(new LinkedHashMap<>(source.getPropertyMapping()));
        }
        return config;
    }

    private void validateSource(BuildDataSourceProperties source,
                                List<BuildSourceValidation.Issue> warnings,
                                List<BuildSourceValidation.Issue> errors) {
        String sourceId = source.getId();
        if (source.getFile() == null || source.getFile().isBlank()) {
            errors.add(new BuildSourceValidation.Issue(sourceId, "数据源文件路径不能为空"));
            return;
        }
        Path file = absolutePath(source.getFile());
        if (!Files.isRegularFile(file)) {
            errors.add(new BuildSourceValidation.Issue(sourceId, "文件不存在: " + file));
        }
        String detectedFormat = inferFormat(file);
        if (source.getFormat() == null || source.getFormat().isBlank()) {
            source.setFormat(detectedFormat);
        }
        if (!RoadSourceFormat.isSupported(source.getFormat())) {
            errors.add(new BuildSourceValidation.Issue(sourceId,
                    "不支持的数据源格式: " + source.getFormat()));
        }
        if (source.getNodesFile() != null && !source.getNodesFile().isBlank()
                && !Files.isRegularFile(absolutePath(source.getNodesFile()))) {
            errors.add(new BuildSourceValidation.Issue(sourceId,
                    "节点文件不存在: " + absolutePath(source.getNodesFile())));
        }
        if (source.getTurnRestrictionsFile() != null
                && !source.getTurnRestrictionsFile().isBlank()
                && !Files.isRegularFile(absolutePath(source.getTurnRestrictionsFile()))) {
            errors.add(new BuildSourceValidation.Issue(sourceId,
                    "转向限制文件不存在: " + absolutePath(source.getTurnRestrictionsFile())));
        }
        if ("shapefile".equals(source.getFormat())) {
            for (String extension : List.of(".dbf", ".shx")) {
                Path sidecar = Path.of(replaceExtension(file.toString(), extension));
                if (!Files.isRegularFile(sidecar)) {
                    warnings.add(new BuildSourceValidation.Issue(sourceId,
                            "缺少 Shapefile 附属文件: " + sidecar.getFileName()));
                }
            }
        }
        validateOverlaySettings(source, warnings, errors);
    }

    private void validateOverlaySettings(BuildDataSourceProperties source,
                                        List<BuildSourceValidation.Issue> warnings,
                                        List<BuildSourceValidation.Issue> errors) {
        String mode = source.getMode() == null ? "add" : source.getMode().trim().toLowerCase(Locale.ROOT);
        if (!List.of("add", "overlay").contains(mode)) {
            errors.add(new BuildSourceValidation.Issue(
                    source.getId(), "mode 只支持 add 或 overlay，当前值: " + source.getMode()));
            return;
        }
        if (!"overlay".equals(mode)) {
            return;
        }
        String strategy = normalizeChoice(source.getMatchStrategy(), "geometry");
        if (!List.of("geometry", "stable_id_then_geometry").contains(strategy)) {
            errors.add(new BuildSourceValidation.Issue(
                    source.getId(), "match_strategy 只支持 geometry 或 stable_id_then_geometry"));
        }
        String onUnmatched = normalizeChoice(source.getOnUnmatched(), "warn");
        if (!List.of("warn", "error").contains(onUnmatched)) {
            errors.add(new BuildSourceValidation.Issue(
                    source.getId(), "on_unmatched 只支持 warn 或 error"));
        }
        String onAmbiguous = normalizeChoice(source.getOnAmbiguous(), "all");
        if (!List.of("all", "best", "error").contains(onAmbiguous)) {
            errors.add(new BuildSourceValidation.Issue(
                    source.getId(), "on_ambiguous 只支持 all、best 或 error"));
        }
        String missingPolicy = normalizeChoice(source.getMissingValuePolicy(), "keep");
        if (!List.of("keep", "clear").contains(missingPolicy)) {
            errors.add(new BuildSourceValidation.Issue(
                    source.getId(), "missing_value_policy 只支持 keep 或 clear"));
        }
        if (source.getMinMatchCoverage() != null
                && (!Double.isFinite(source.getMinMatchCoverage())
                || source.getMinMatchCoverage() < 0
                || source.getMinMatchCoverage() > 1)) {
            errors.add(new BuildSourceValidation.Issue(
                    source.getId(), "min_match_coverage 必须在 0 到 1 之间"));
        }
        if ("stable_id_then_geometry".equals(strategy)
                && (source.getStableIdColumn() == null || source.getStableIdColumn().isBlank())) {
            warnings.add(new BuildSourceValidation.Issue(
                    source.getId(), "未指定 stable_id_column，将尝试使用 road_id、osm_id、feature_id 等常见列"));
        }
        if ("clear".equals(missingPolicy)) {
            warnings.add(new BuildSourceValidation.Issue(
                    source.getId(), "missing_value_policy=clear 会把缺失的覆盖字段显式清零，请确认数据完整"));
        }
    }

    private BuildSourcePlan normalize(BuildSourcePlan incoming) {
        BuildSourcePlan candidate = incoming == null ? new BuildSourcePlan() : incoming.copy();
        if (candidate.getProfiles() == null) {
            candidate.setProfiles(new ArrayList<>());
        }
        if (candidate.getProfiles().isEmpty()) {
            candidate.setProfiles(new ArrayList<>(getAvailableProfiles()));
        }
        if (candidate.getSources() == null) {
            candidate.setSources(new ArrayList<>());
        }
        for (BuildDataSourceProperties source : candidate.getSources()) {
            if (source.getId() == null || source.getId().isBlank()) {
                source.setId(UUID.randomUUID().toString());
            }
            if (source.getName() == null || source.getName().isBlank()) {
                source.setName(source.getFile() == null ? "未命名来源" : Path.of(source.getFile()).getFileName().toString());
            }
            String inferredFormat = inferFormat(source.getFile() == null ? null : absolutePath(source.getFile()));
            if (!inferredFormat.isBlank()) {
                source.setFormat(inferredFormat);
            } else if (source.getFormat() == null || source.getFormat().isBlank()) {
                source.setFormat("");
            } else {
                source.setFormat(normalizeFormat(source.getFormat()));
            }
            source.setMode(normalizeChoice(source.getMode(), "add"));
            source.setMatchStrategy(normalizeChoice(source.getMatchStrategy(), "geometry"));
            source.setOnUnmatched(normalizeChoice(source.getOnUnmatched(), "warn"));
            source.setOnAmbiguous(normalizeChoice(source.getOnAmbiguous(), "all"));
            source.setMissingValuePolicy(normalizeChoice(source.getMissingValuePolicy(), "keep"));
            if (source.getOverlayTags() == null) {
                source.setOverlayTags(new ArrayList<>());
            }
        }
        return candidate;
    }

    private String normalizeChoice(String value, String defaultValue) {
        return value == null || value.isBlank()
                ? defaultValue
                : value.trim().toLowerCase(Locale.ROOT);
    }

    private String inferFormat(Path file) {
        return RoadSourceFormat.detect(file);
    }

    private EncoderNameEnum findEncoderName(String profileName) {
        return Arrays.stream(EncoderNameEnum.values())
                .filter(value -> value.encoderName.equalsIgnoreCase(profileName))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("无法识别 Profile encoder: " + profileName));
    }

    private String selectUploadedFile(String role, List<String> files) {
        if (!"data".equals(role)) {
            return files.get(0);
        }
        for (String path : files) {
            if (path.toLowerCase(Locale.ROOT).endsWith(".shp")) {
                return path;
            }
        }
        for (String path : files) {
            String format = inferFormat(Path.of(path));
            if (!format.isBlank()) {
                return path;
            }
        }
        throw new IllegalArgumentException("无法识别上传的数据源格式");
    }

    private String sanitizeFilename(String original) {
        String filename = Path.of(original).getFileName().toString();
        if (filename.isBlank() || filename.contains("..")) {
            throw new IllegalArgumentException("非法上传文件名: " + original);
        }
        return filename;
    }

    private String normalizeFormat(String format) {
        return RoadSourceFormat.normalize(format);
    }

    private Path absolutePath(String value) {
        Path path = Path.of(value);
        return path.isAbsolute() ? path.normalize() : path.toAbsolutePath().normalize();
    }

    private String replaceExtension(String file, String extension) {
        int dot = file.lastIndexOf('.');
        return (dot < 0 ? file : file.substring(0, dot)) + extension;
    }

    private String firstErrorMessage(BuildSourceValidation validation) {
        return validation.getErrors().isEmpty()
                ? "数据源配置无效"
                : validation.getErrors().get(0).message();
    }

    private BuildSourcePlan readPlan() {
        if (!Files.isRegularFile(planFile)) {
            BuildSourcePlan empty = new BuildSourcePlan();
            empty.setProfiles(new ArrayList<>(getAvailableProfiles()));
            return empty;
        }
        try {
            BuildSourcePlan loaded = MAPPER.readValue(planFile.toFile(), BuildSourcePlan.class);
            return normalize(loaded);
        } catch (IOException e) {
            LOGGER.warn("读取建图数据源计划失败: " + planFile, e);
            BuildSourcePlan empty = new BuildSourcePlan();
            empty.setProfiles(new ArrayList<>(getAvailableProfiles()));
            return empty;
        }
    }

    private void persist(BuildSourcePlan value) {
        try {
            Files.createDirectories(storeDirectory);
            Path temporary = planFile.resolveSibling(planFile.getFileName() + ".tmp");
            MAPPER.writeValue(temporary.toFile(), value);
            try {
                Files.move(temporary, planFile, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, planFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("保存建图数据源计划失败: " + planFile, e);
        }
    }

    private ManagedBuildDataSource createManagedDataSource(BuildSourcePlan completedPlan) {
        ManagedBuildDataSource managed = new ManagedBuildDataSource();
        managed.setId(UUID.randomUUID().toString());
        managed.setName(managedSourceName(completedPlan));
        managed.setCreatedAt(Instant.now().toString());
        managed.setProfiles(new ArrayList<>(completedPlan.getProfiles()));
        managed.setSources(new ArrayList<>(completedPlan.getSources().stream()
                .filter(BuildDataSourceProperties::isEnabled)
                .toList()));
        if (completedPlan.getStatus() != null) {
            managed.setStartedAt(completedPlan.getStatus().getStartedAt());
            managed.setFinishedAt(completedPlan.getStatus().getFinishedAt());
        }
        return managed;
    }

    private String managedSourceName(BuildSourcePlan completedPlan) {
        List<BuildDataSourceProperties> sources = completedPlan.getSources().stream()
                .filter(BuildDataSourceProperties::isEnabled)
                .toList();
        if (sources.isEmpty()) {
            return "未命名建图数据源";
        }
        if (sources.size() == 1) {
            BuildDataSourceProperties source = sources.get(0);
            return source.getName() == null || source.getName().isBlank()
                    ? source.getFile()
                    : source.getName();
        }
        BuildDataSourceProperties first = sources.get(0);
        String firstName = first.getName() == null || first.getName().isBlank()
                ? first.getFile()
                : first.getName();
        return (firstName == null || firstName.isBlank() ? "首个来源" : firstName)
                + " 等 " + sources.size() + " 个数据源";
    }

    private List<ManagedBuildDataSource> readManagedSources() {
        if (!Files.isRegularFile(managedSourcesFile)) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(MAPPER.readValue(
                    managedSourcesFile.toFile(),
                    new TypeReference<List<ManagedBuildDataSource>>() {
                    }));
        } catch (IOException e) {
            LOGGER.warn("读取数据源管理记录失败: " + managedSourcesFile, e);
            return new ArrayList<>();
        }
    }

    private void persistManagedSources() {
        try {
            Files.createDirectories(storeDirectory);
            Path temporary = managedSourcesFile.resolveSibling(
                    managedSourcesFile.getFileName() + ".tmp");
            MAPPER.writeValue(temporary.toFile(), managedSources);
            try {
                Files.move(temporary, managedSourcesFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, managedSourcesFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("保存数据源管理记录失败: " + managedSourcesFile, e);
        }
    }

    @PreDestroy
    public void shutdown() {
        buildExecutor.shutdownNow();
    }

    public record BuildUploadResult(String primaryFile, String nodesFile,
                                    String turnRestrictionsFile, List<String> files,
                                    String format) {
    }
}
