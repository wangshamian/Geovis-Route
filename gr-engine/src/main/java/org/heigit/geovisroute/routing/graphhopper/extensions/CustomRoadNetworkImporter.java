package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.carrotsearch.hppc.BitSet;
import com.graphhopper.reader.osm.OSMRestrictionException;
import com.graphhopper.reader.osm.RestrictionTagParser;
import com.graphhopper.reader.osm.RestrictionType;
import com.graphhopper.reader.ReaderWay;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.util.AllEdgesIterator;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.routing.util.OSMParsers;
import com.graphhopper.routing.util.parsers.helpers.OSMValueExtractor;
import com.graphhopper.routing.util.parsers.RestrictionSetter;
import com.graphhopper.search.KVStorage.KValue;
import com.graphhopper.storage.BaseGraph;
import com.graphhopper.storage.GraphExtension;
import com.graphhopper.storage.RAMDirectory;
import com.graphhopper.storage.index.LocationIndex;
import com.graphhopper.storage.index.LocationIndexTree;
import com.graphhopper.storage.index.Snap;
import com.graphhopper.util.DistanceCalcEarth;
import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.Parameters;
import com.graphhopper.util.PointList;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.HeavyVehicleAttributesGraphStorage;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.GraphStorageUtils;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.OsmIdGraphStorage;
import org.locationtech.jts.geom.Coordinate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 统一路网导入器，支持 OSM/PBF、GeoPackage、Shapefile、GeoJSON 和 CSV。
 * <p>
 * 支持两种模式：
 * <ul>
 *   <li>{@code add}：把外部线状道路注入路网图；显式节点 ID 会保持来源拓扑。</li>
 *   <li>{@code overlay}：按几何匹配已有 OSM 边，只覆盖限高、限宽、限重等属性，不新增边。</li>
 * </ul>
 * 必须在 GraphHopper 的 importOSM() 之后、postImportOSM()/cleanUp()/postProcessing() 之前调用，
 * 这样新增的边或属性才会参与位置索引、子网络过滤和 CH/Core/等时圈预处理。
 */
public class CustomRoadNetworkImporter {
    private static final Logger LOGGER = LoggerFactory.getLogger(CustomRoadNetworkImporter.class);
    private static final double COORD_KEY_SCALE = 1_000_000d;
    private static final double METERS_PER_DEGREE = 111_320d;
    private static final double MIN_PARALLEL_COSINE = 0.7d;
    private static final String ROAD_ID_TAG = RoadSourceFeatureSupport.ROAD_ID_TAG;

    private static final Map<String, Integer> RESTRICTION_INDEX = Map.of(
            "maxheight", VehicleDimensionRestrictions.MAX_HEIGHT,
            "maxwidth", VehicleDimensionRestrictions.MAX_WIDTH,
            "maxweight", VehicleDimensionRestrictions.MAX_WEIGHT,
            "maxlength", VehicleDimensionRestrictions.MAX_LENGTH,
            "maxaxleload", VehicleDimensionRestrictions.MAX_AXLE_LOAD,
            "maxgradient", VehicleDimensionRestrictions.MAX_GRADIENT,
            "maxforddepth", VehicleDimensionRestrictions.MAX_FORD_DEPTH,
            "maxbridgeload", VehicleDimensionRestrictions.MAX_BRIDGE_LOAD);
    private static final Map<String, String> ENCODED_VALUE_KEYS = Map.of(
            "maxheight", "max_height",
            "maxwidth", "max_width",
            "maxweight", "max_weight",
            "maxlength", "max_length",
            "maxaxleload", "max_axle_load");
    private static final Set<String> WEIGHT_TAGS = Set.of("maxweight", "maxaxleload", "maxbridgeload");
    private static final Set<String> PERCENT_TAGS = Set.of("maxgradient");

    private final BaseGraph graph;
    private final EncodingManager encodingManager;
    private final OSMParsers osmParsers;
    private final UnifiedRoadSourceReader sourceReader = new UnifiedRoadSourceReader();
    private final GraphProcessContext processContext;
    // 动态道路使用超出真实 OSM way id 范围的合成 id，避免与 OSM 数据冲突。
    private long nextWayId = 2_000_000_000L;

    public CustomRoadNetworkImporter(BaseGraph graph, EncodingManager encodingManager, OSMParsers osmParsers) {
        this(graph, encodingManager, osmParsers, null);
    }

    public CustomRoadNetworkImporter(BaseGraph graph, EncodingManager encodingManager,
                                     OSMParsers osmParsers, GraphProcessContext processContext) {
        this.graph = graph;
        this.encodingManager = encodingManager;
        this.osmParsers = osmParsers;
        this.processContext = processContext;
    }

    public ImportSummary importRoads(CustomRoadNetworkProperties config) {
        RoadSourceImportResult result = importSource(config);
        return new ImportSummary(result.mode(), result.nodesAdded(), result.edgesAdded(),
                result.matchedFeatures(), result.matchedEdges(), result.skippedFeatures(),
                result.unmatchedFeatures(), result.ambiguousFeatures());
    }

    public RoadSourceImportResult importSource(CustomRoadNetworkProperties config) {
        Path file = Path.of(config.getFile());
        RoadSourceData sourceData;
        try {
            sourceData = sourceReader.read(config);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read custom road network file: " + file.toAbsolutePath(), e);
        }
        ImportSummary summary = importFeatures(sourceData.features(), sourceData.turnRestrictions(),
                config, file.toAbsolutePath().toString());
        return new RoadSourceImportResult(
                sourceData.sourceId(),
                sourceData.format(),
                summary.getMode(),
                sourceData.stats().featureCount(),
                sourceData.stats().segmentCount(),
                sourceData.stats().lengthMeters(),
                sourceData.stats().invalidCoordinateCount(),
                summary.getNodesAdded(),
                summary.getEdgesAdded(),
                summary.getMatchedFeatures(),
                summary.getMatchedEdges(),
                summary.getSkipped(),
                summary.getUnmatchedFeatures(),
                summary.getAmbiguousFeatures(),
                sourceData.warnings());
    }

    /**
     * 直接导入内存中的 GeoJSON 文本，供运行时动态加载路网使用。
     */
    public ImportSummary importGeoJson(String geoJson, CustomRoadNetworkProperties config) {
        RoadSourceImportResult result = importGeoJsonSource(geoJson, config);
        return new ImportSummary(result.mode(), result.nodesAdded(), result.edgesAdded(),
                result.matchedFeatures(), result.matchedEdges(), result.skippedFeatures(),
                result.unmatchedFeatures(), result.ambiguousFeatures());
    }

    public RoadSourceImportResult importGeoJsonSource(String geoJson,
                                                      CustomRoadNetworkProperties config) {
        RoadSourceData data = new RoadSourceData("runtime-api", RoadSourceFormat.GEOJSON,
                sourceReader.readGeoJson(geoJson, config), List.of(), List.of());
        ImportSummary summary = importFeatures(data.features(), data.turnRestrictions(),
                config, "runtime-api");
        return new RoadSourceImportResult(
                data.sourceId(), data.format(), summary.getMode(),
                data.stats().featureCount(), data.stats().segmentCount(),
                data.stats().lengthMeters(), data.stats().invalidCoordinateCount(),
                summary.getNodesAdded(), summary.getEdgesAdded(),
                summary.getMatchedFeatures(), summary.getMatchedEdges(),
                summary.getSkipped(), summary.getUnmatchedFeatures(),
                summary.getAmbiguousFeatures(), data.warnings());
    }

    private ImportSummary importFeatures(List<RoadFeature> features,
                                         List<TurnRestrictionSpec> turnRestrictions,
                                         CustomRoadNetworkProperties config,
                                         String source) {
        if (features.isEmpty()) {
            LOGGER.warn("自定义路网中未找到可导入的线状几何数据: {}", source);
            return new ImportSummary(config.getMode(), 0, 0, 0, 0, 0);
        }

        String mode = config.getMode() == null ? "add" : config.getMode().trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "overlay" -> overlayRoads(features, config, source);
            case "add" -> addRoads(features, turnRestrictions, config, source);
            default -> throw new IllegalArgumentException(
                    "Unknown custom_roads.mode '" + config.getMode() + "', expected 'add' or 'overlay'");
        };
    }

    private ImportSummary addRoads(List<RoadFeature> features,
                                   List<TurnRestrictionSpec> turnRestrictions,
                                   CustomRoadNetworkProperties config,
                                   String source) {
        double snapRadius = config.getSnapRadius() == null ? 0d : config.getSnapRadius();
        double endpointTolerance = config.getEndpointSnapTolerance() == null
                ? 0d : config.getEndpointSnapTolerance();
        double intersectionTolerance = config.getIntersectionTolerance() == null
                ? endpointTolerance : config.getIntersectionTolerance();
        String existingRoadStrategy = normalizeChoice(config.getExistingRoadStrategy(), "append");
        if (!List.of("append", "overlay").contains(existingRoadStrategy)) {
            throw new IllegalArgumentException(
                    "custom_roads.existing_road_strategy must be append or overlay");
        }
        boolean overwriteExisting = "overlay".equals(existingRoadStrategy);
        double matchTolerance = config.getMatchTolerance() == null ? 10d : config.getMatchTolerance();
        double minCoverage = config.getMinMatchCoverage() == null ? 0d : config.getMinMatchCoverage();
        String matchStrategy = normalizeChoice(config.getMatchStrategy(), "geometry");
        String onAmbiguous = normalizeChoice(config.getOnAmbiguous(), "all");
        String missingValuePolicy = normalizeChoice(config.getMissingValuePolicy(), "keep");
        if (overwriteExisting) {
            if (matchTolerance <= 0) {
                throw new IllegalArgumentException("custom_roads.match_tolerance must be greater than 0");
            }
            if (!Double.isFinite(minCoverage) || minCoverage < 0 || minCoverage > 1) {
                throw new IllegalArgumentException(
                        "custom_roads.min_match_coverage must be between 0 and 1");
            }
            if (!List.of("geometry", "stable_id_then_geometry").contains(matchStrategy)) {
                throw new IllegalArgumentException(
                        "custom_roads.match_strategy must be geometry or stable_id_then_geometry");
            }
            if (!List.of("all", "best", "error").contains(onAmbiguous)) {
                throw new IllegalArgumentException("custom_roads.on_ambiguous must be all, best or error");
            }
            if (!List.of("keep", "clear").contains(missingValuePolicy)) {
                throw new IllegalArgumentException(
                        "custom_roads.missing_value_policy must be keep or clear");
            }
        }

        List<String> overlayTags = overlayTags(config);
        HeavyVehicleAttributesGraphStorage hgvStorage =
                overwriteExisting ? findUsableHgvStorage() : null;
        Map<String, DecimalEncodedValue> encodedValues =
                overwriteExisting ? resolveEncodedValues(overlayTags) : Map.of();
        Map<Long, Integer> customNodes = new HashMap<>();
        Map<String, Integer> topologyNodes = new HashMap<>();
        Map<Integer, List<Integer>> incidentEdges = new HashMap<>();
        Map<Long, List<Integer>> edgesBetweenNodes = new HashMap<>();
        RoadTopologyNormalizer.NormalizedNetwork network = new RoadTopologyNormalizer().normalize(
                features, endpointTolerance, intersectionTolerance, config.isSplitIntersections());
        double indexMargin = Math.max(1d, Math.max(snapRadius, overwriteExisting ? matchTolerance : 0d));
        LocationIndex locationIndex = graph.getEdges() > 0
                && (snapRadius > 0 || overwriteExisting)
                ? buildLocationIndex(features, indexMargin)
                : null;
        Map<String, Set<Integer>> stableIdIndex =
                overwriteExisting && "stable_id_then_geometry".equals(matchStrategy)
                        ? buildStableIdIndex() : Map.of();

        int createdNodes = 0;
        int createdEdges = 0;
        int skippedWays = 0;
        int matchedFeatures = 0;
        int matchedEdges = 0;
        try {
            for (RoadTopologyNormalizer.NormalizedEdge edge : network.edges()) {
                double[] fromCoordinate = network.nodes().get(edge.fromNode());
                double[] toCoordinate = network.nodes().get(edge.toNode());
                if (fromCoordinate == null || toCoordinate == null) {
                    skippedWays++;
                    continue;
                }

                if (overwriteExisting && locationIndex != null) {
                    RoadFeature edgeFeature = new RoadFeature(edge.feature().getTags());
                    edgeFeature.getLines().add(edge.geometry());
                    double[] restrictionValues = parseRestrictions(edgeFeature.getTags(), overlayTags);
                    if (hasRestriction(restrictionValues) || "clear".equals(missingValuePolicy)) {
                        MatchSelection selection = resolveMatch(edgeFeature, config, matchStrategy,
                                matchTolerance, minCoverage, stableIdIndex, locationIndex);
                        if (selection.ambiguous() && "error".equals(onAmbiguous)) {
                            throw new IllegalArgumentException("add 冲突要素 '"
                                    + featureName(edgeFeature) + "' 匹配到 "
                                    + selection.edgeIds().size() + " 条边，on_ambiguous=error");
                        }
                        Set<Integer> selectedEdges = selection.edgeIds();
                        if (selection.ambiguous() && "best".equals(onAmbiguous)) {
                            Integer best = bestGeometryEdge(selection.scores());
                            selectedEdges = best == null ? Set.of() : Set.of(best);
                        }
                        if (!selectedEdges.isEmpty()) {
                            matchedFeatures++;
                            int applied = 0;
                            for (int edgeId : selectedEdges) {
                                applied += applyToEdge(edgeId, restrictionValues, overlayTags,
                                        hgvStorage, encodedValues,
                                        "clear".equals(missingValuePolicy));
                            }
                            matchedEdges += applied;
                            if (applied == 0) {
                                skippedWays++;
                            }
                            continue;
                        }
                    }
                }

                int nodesBefore = graph.getNodes();
                int from = resolveTopologyNode(edge.fromNode(), fromCoordinate[0], fromCoordinate[1],
                        snapRadius, locationIndex, topologyNodes, customNodes);
                int to = resolveTopologyNode(edge.toNode(), toCoordinate[0], toCoordinate[1],
                        snapRadius, locationIndex, topologyNodes, customNodes);
                createdNodes += graph.getNodes() - nodesBefore;
                if (from == to) {
                    skippedWays++;
                    continue;
                }

                Map<String, String> tags = mergeTags(config.getTags(), edge.feature().getTags());
                int createdEdge = createEdge(from, to, tags, edge.geometry());
                if (createdEdge >= 0) {
                    createdEdges++;
                    incidentEdges.computeIfAbsent(from, ignored -> new ArrayList<>()).add(createdEdge);
                    incidentEdges.computeIfAbsent(to, ignored -> new ArrayList<>()).add(createdEdge);
                    edgesBetweenNodes.computeIfAbsent(nodePairKey(from, to),
                            ignored -> new ArrayList<>()).add(createdEdge);
                } else {
                    skippedWays++;
                }
            }
        applyTurnRestrictions(turnRestrictions, topologyNodes, incidentEdges, edgesBetweenNodes);
        } finally {
            close(locationIndex);
        }

        if (createdNodes == 0 && createdEdges == 0) {
            if (matchedFeatures == 0) {
                LOGGER.warn("自定义路网未创建任何节点或边，请检查来源内容、节点 ID 和道路标签: {}", source);
            }
        } else {
            LOGGER.info("已导入自定义路网 {}: nodes={}, edges={}, skippedSegments={}, snapRadius={}m",
                    source, createdNodes, createdEdges, skippedWays, snapRadius);
        }
        if (overwriteExisting) {
            LOGGER.info("add 模式重复道路处理来自 {}: strategy=overlay, matchedFeatures={}, "
                            + "matchedEdges={}, createdEdges={}, skippedSegments={}",
                    source, matchedFeatures, matchedEdges, createdEdges, skippedWays);
        }
        return new ImportSummary("add", createdNodes, createdEdges, matchedFeatures, matchedEdges,
                skippedWays);
    }

    private ImportSummary overlayRoads(List<RoadFeature> features, CustomRoadNetworkProperties config, String source) {
        HeavyVehicleAttributesGraphStorage hgvStorage = findUsableHgvStorage();
        List<String> overlayTags = overlayTags(config);
        Map<String, DecimalEncodedValue> encodedValues = resolveEncodedValues(overlayTags);

        if (hgvStorage == null && encodedValues.isEmpty()) {
            LOGGER.info("跳过自定义路网叠加: 当前 profile 既没有 ext_storages.HeavyVehicle (restrictions: true) "
                    + "也没有可用的 encoded value {}", ENCODED_VALUE_KEYS.values());
            return new ImportSummary("overlay", 0, 0, 0, 0, features.size());
        }

        OverlayPlan plan = planOverlay(features, config, source);
        int matchedEdges = 0;
        boolean clearMissing = "clear".equalsIgnoreCase(plan.missingValuePolicy());
        for (OverlayMatch match : plan.matches()) {
            for (int edgeId : match.edgeIds()) {
                matchedEdges += applyToEdge(edgeId, match.restrictionValues(),
                        overlayTags, hgvStorage, encodedValues, clearMissing);
            }
        }

        LOGGER.info("自定义路网叠加来自 {}: matchedFeatures={}, matchedEdges={}, unmatchedFeatures={}, "
                        + "ambiguousFeatures={}, skippedFeatures={}, strategy={}, tolerance={}m, "
                        + "minCoverage={}, onUnmatched={}, onAmbiguous={}, hgvStorage={}, encodedValues={}",
                source, plan.matchedFeatures(), matchedEdges, plan.unmatchedFeatures(),
                plan.ambiguousFeatures(), plan.skippedFeatures(), plan.matchStrategy(), plan.tolerance(),
                plan.minCoverage(), plan.onUnmatched(), plan.onAmbiguous(),
                hgvStorage != null, encodedValues.keySet());
        return new ImportSummary("overlay", 0, 0, plan.matchedFeatures(), matchedEdges,
                plan.skippedFeatures(), plan.unmatchedFeatures(), plan.ambiguousFeatures());
    }

    /**
     * 在不修改图的条件下检查 overlay 匹配结果，供建图管理页面预检使用。
     */
    public OverlayPreview previewOverlay(CustomRoadNetworkProperties config) {
        Path file = Path.of(config.getFile());
        try {
            RoadSourceData sourceData = sourceReader.read(config);
            return previewOverlay(config, sourceData);
        } catch (IOException e) {
            throw new IllegalStateException("读取 overlay 来源失败: " + file.toAbsolutePath(), e);
        }
    }

    public OverlayPreview previewOverlay(CustomRoadNetworkProperties config,
                                         RoadSourceData sourceData) {
        List<RoadFeature> features = sourceData.features();
        if (features.isEmpty()) {
            return new OverlayPreview(false, 0, 0, 0, 0, 0,
                    firstWarning(sourceData, "来源中没有可匹配的线状要素"));
        }
        boolean applicable = findUsableHgvStorage() != null
                || !resolveEncodedValues(overlayTags(config)).isEmpty();
        OverlayPlan plan = planOverlay(features, config,
                "source:" + sourceData.sourceId());
        int matchedEdges = plan.matches().stream().mapToInt(match -> match.edgeIds().size()).sum();
        return new OverlayPreview(applicable, features.size(), plan.matchedFeatures(), matchedEdges,
                plan.unmatchedFeatures(), plan.ambiguousFeatures(),
                applicable ? null
                        : "当前 Profile 没有启用重车限制存储或可覆盖的限制字段，匹配结果仅供参考");
    }

    private String firstWarning(RoadSourceData sourceData, String fallback) {
        return sourceData.warnings().isEmpty() ? fallback : sourceData.warnings().get(0);
    }

    private OverlayPlan planOverlay(List<RoadFeature> features,
                                    CustomRoadNetworkProperties config,
                                    String source) {
        double tolerance = config.getMatchTolerance() == null ? 10d : config.getMatchTolerance();
        if (tolerance <= 0) {
            throw new IllegalArgumentException("custom_roads.match_tolerance must be greater than 0");
        }
        double minCoverage = config.getMinMatchCoverage() == null ? 0d : config.getMinMatchCoverage();
        if (!Double.isFinite(minCoverage) || minCoverage < 0 || minCoverage > 1) {
            throw new IllegalArgumentException("custom_roads.min_match_coverage must be between 0 and 1");
        }
        String matchStrategy = normalizeChoice(config.getMatchStrategy(), "geometry");
        if (!List.of("geometry", "stable_id_then_geometry").contains(matchStrategy)) {
            throw new IllegalArgumentException(
                    "custom_roads.match_strategy must be geometry or stable_id_then_geometry");
        }
        String onUnmatched = normalizeChoice(config.getOnUnmatched(), "warn");
        if (!List.of("warn", "error").contains(onUnmatched)) {
            throw new IllegalArgumentException("custom_roads.on_unmatched must be warn or error");
        }
        String onAmbiguous = normalizeChoice(config.getOnAmbiguous(), "all");
        if (!List.of("all", "best", "error").contains(onAmbiguous)) {
            throw new IllegalArgumentException("custom_roads.on_ambiguous must be all, best or error");
        }
        String missingValuePolicy = normalizeChoice(config.getMissingValuePolicy(), "keep");
        if (!List.of("keep", "clear").contains(missingValuePolicy)) {
            throw new IllegalArgumentException("custom_roads.missing_value_policy must be keep or clear");
        }

        List<String> overlayTags = overlayTags(config);
        LocationIndex locationIndex = buildLocationIndex(features, Math.max(1d, tolerance));
        Map<String, Set<Integer>> stableIdIndex = "stable_id_then_geometry".equals(matchStrategy)
                ? buildStableIdIndex() : Map.of();
        List<OverlayMatch> matches = new ArrayList<>();
        int unmatchedFeatures = 0;
        int ambiguousFeatures = 0;
        int skippedFeatures = 0;
        try {
            for (RoadFeature feature : features) {
                double[] restrictionValues = parseRestrictions(feature.getTags(), overlayTags);
                if (!hasRestriction(restrictionValues) && "keep".equals(missingValuePolicy)) {
                    skippedFeatures++;
                    LOGGER.warn("自定义路网要素 '{}' 不含任何叠加标签 {}，跳过",
                            feature.getTags().get("name"), overlayTags);
                    continue;
                }

                MatchSelection selection = resolveMatch(feature, config, matchStrategy, tolerance,
                        minCoverage, stableIdIndex, locationIndex);
                if (selection.edgeIds().isEmpty()) {
                    unmatchedFeatures++;
                    LOGGER.warn("自定义路网要素 '{}' 在 {}m 范围内未匹配到任何已有道路，strategy={}",
                            feature.getTags().get("name"), tolerance, matchStrategy);
                    continue;
                }
                if (selection.ambiguous()) {
                    ambiguousFeatures++;
                    if ("error".equals(onAmbiguous)) {
                        throw new IllegalArgumentException("overlay 要素 '"
                                + featureName(feature) + "' 匹配到 " + selection.edgeIds().size()
                                + " 条边，on_ambiguous=error");
                    }
                }
                Set<Integer> selectedEdges = selection.edgeIds();
                if (selection.ambiguous() && "best".equals(onAmbiguous)) {
                    Integer best = bestGeometryEdge(selection.scores());
                    selectedEdges = best == null ? Set.of() : Set.of(best);
                }
                matches.add(new OverlayMatch(restrictionValues, selectedEdges));
            }
            if (unmatchedFeatures > 0 && "error".equals(onUnmatched)) {
                throw new IllegalArgumentException("overlay 来源 " + source + " 有 "
                        + unmatchedFeatures + " 个要素未匹配到已有道路，on_unmatched=error");
            }
        } finally {
            close(locationIndex);
        }
        return new OverlayPlan(matches, unmatchedFeatures, ambiguousFeatures, skippedFeatures,
                matchStrategy, tolerance, minCoverage, onUnmatched, onAmbiguous, missingValuePolicy);
    }

    private MatchSelection resolveMatch(RoadFeature feature,
                                        CustomRoadNetworkProperties config,
                                        String matchStrategy,
                                        double tolerance,
                                        double minCoverage,
                                        Map<String, Set<Integer>> stableIdIndex,
                                        LocationIndex locationIndex) {
        if ("stable_id_then_geometry".equals(matchStrategy)) {
            String stableId = feature.getTags().get(ROAD_ID_TAG);
            if (stableId != null && !stableId.isBlank()) {
                Set<Integer> stableMatches = stableIdIndex.get(stableId.trim());
                if (stableMatches != null && !stableMatches.isEmpty()) {
                    return new MatchSelection(new LinkedHashSet<>(stableMatches),
                            false, "stable_id", 1d, Map.of());
                }
            }
        }
        GeometryMatch geometryMatch = findGeometryMatches(feature, tolerance, locationIndex);
        if (geometryMatch.coverage() + 1e-9 < minCoverage) {
            return new MatchSelection(Set.of(), false, "geometry", geometryMatch.coverage(),
                    geometryMatch.scores());
        }
        boolean ambiguous = geometryMatch.edgeIds().size() > 1;
        return new MatchSelection(geometryMatch.edgeIds(), ambiguous, "geometry",
                geometryMatch.coverage(), geometryMatch.scores());
    }

    private Integer bestGeometryEdge(Map<Integer, EdgeScore> scores) {
        return scores.entrySet().stream()
                .max(Comparator
                        .comparingInt((Map.Entry<Integer, EdgeScore> entry) -> entry.getValue().hits)
                        .thenComparingDouble(entry -> -entry.getValue().averageDistance()))
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    private List<String> overlayTags(CustomRoadNetworkProperties config) {
        List<String> configured = config.getOverlayTags() == null || config.getOverlayTags().isEmpty()
                ? List.of("maxheight", "maxwidth", "maxweight", "maxlength", "maxaxleload",
                "maxgradient", "maxforddepth", "maxbridgeload")
                : config.getOverlayTags();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String tag : configured) {
            if (tag != null && !tag.isBlank()) {
                normalized.add(tag.trim().toLowerCase(Locale.ROOT));
            }
        }
        return new ArrayList<>(normalized);
    }

    private Map<String, Set<Integer>> buildStableIdIndex() {
        Map<String, Set<Integer>> result = new HashMap<>();
        OsmIdGraphStorage osmIdStorage = GraphStorageUtils.getGraphExtension(graph, OsmIdGraphStorage.class);
        AllEdgesIterator iterator = graph.getAllEdges();
        while (iterator.next()) {
            Object roadId = iterator.getValue(ROAD_ID_TAG);
            if (roadId != null && !String.valueOf(roadId).isBlank()) {
                result.computeIfAbsent(String.valueOf(roadId).trim(), ignored -> new LinkedHashSet<>())
                        .add(iterator.getEdge());
            }
            if (osmIdStorage != null) {
                long osmId = osmIdStorage.getEdgeValue(iterator.getEdge());
                if (osmId != 0) {
                    result.computeIfAbsent(String.valueOf(osmId), ignored -> new LinkedHashSet<>())
                            .add(iterator.getEdge());
                }
            }
        }
        return result;
    }

    private String normalizeChoice(String value, String defaultValue) {
        return value == null || value.isBlank()
                ? defaultValue
                : value.trim().toLowerCase(Locale.ROOT);
    }

    private String featureName(RoadFeature feature) {
        String name = feature.getTags().get("name");
        if (name != null && !name.isBlank()) {
            return name;
        }
        String roadId = feature.getTags().get(ROAD_ID_TAG);
        return roadId == null || roadId.isBlank() ? "<未命名>" : roadId;
    }

    private HeavyVehicleAttributesGraphStorage findUsableHgvStorage() {
        if (graph.getExtensions() == null) {
            return null;
        }
        HeavyVehicleAttributesGraphStorage storage = null;
        for (GraphExtension extension : graph.getExtensions().getExtensions()) {
            if (extension instanceof HeavyVehicleAttributesGraphStorage hgv) {
                storage = hgv;
                break;
            }
        }
        if (storage == null) {
            return null;
        }
        try {
            storage.getEdgeRestrictionValues(0, new double[VehicleDimensionRestrictions.COUNT]);
            return storage;
        } catch (RuntimeException e) {
            LOGGER.warn("HeavyVehicle 存储存在但限制功能未启用: {}", e.getMessage());
            return null;
        }
    }

    private Map<String, DecimalEncodedValue> resolveEncodedValues(List<String> overlayTags) {
        Map<String, DecimalEncodedValue> result = new LinkedHashMap<>();
        for (String tag : overlayTags) {
            String key = ENCODED_VALUE_KEYS.get(tag);
            if (key == null || !encodingManager.hasEncodedValue(key)) {
                continue;
            }
            result.put(tag, encodingManager.getDecimalEncodedValue(key));
        }
        return result;
    }

    private double[] parseRestrictions(Map<String, String> tags, List<String> overlayTags) {
        double[] values = new double[VehicleDimensionRestrictions.COUNT];
        for (String tag : overlayTags) {
            if (!RESTRICTION_INDEX.containsKey(tag)) {
                LOGGER.warn("不支持的 custom_roads.overlay_tags 项 '{}'，应为以下之一 {}",
                        tag, RESTRICTION_INDEX.keySet());
                continue;
            }
            String raw = tags.get(tag);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            double value;
            if (WEIGHT_TAGS.contains(tag)) {
                value = OSMValueExtractor.stringToTons(raw);
            } else if (PERCENT_TAGS.contains(tag)) {
                value = parsePercent(raw);
            } else {
                value = OSMValueExtractor.stringToMeter(raw);
            }
            if (Double.isNaN(value) || value <= 0) {
                LOGGER.warn("无法解析 '{}' 的取值 '{}'（自定义路网要素 '{}'），跳过该标签",
                        tag, raw, tags.get("name"));
                continue;
            }
            values[RESTRICTION_INDEX.get(tag)] = value;
        }
        return values;
    }

    private double parsePercent(String raw) {
        String normalized = raw.trim().replace(',', '.');
        if (normalized.endsWith("%")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        try {
            return Double.parseDouble(normalized);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private boolean hasRestriction(double[] values) {
        for (double value : values) {
            if (value > 0) {
                return true;
            }
        }
        return false;
    }

    private GeometryMatch findGeometryMatches(RoadFeature feature, double tolerance,
                                              LocationIndex locationIndex) {
        Map<Integer, EdgeScore> scores = new LinkedHashMap<>();
        int totalSamples = 0;
        for (List<double[]> line : feature.getLines()) {
            for (int i = 1; i < line.size(); i++) {
                double[] start = line.get(i - 1);
                double[] end = line.get(i);
                double segmentDistance = DistanceCalcEarth.DIST_EARTH.calcDist(
                        start[0], start[1], end[0], end[1]);
                if (segmentDistance < 0.5) {
                    continue;
                }
                int samples = Math.max(2, (int) Math.ceil(segmentDistance / Math.max(5d, tolerance / 2d)));
                for (int sample = 0; sample <= samples; sample++) {
                    totalSamples++;
                    double ratio = (double) sample / samples;
                    double lat = start[0] + (end[0] - start[0]) * ratio;
                    double lon = start[1] + (end[1] - start[1]) * ratio;
                    Snap snap = locationIndex.findClosest(lat, lon, EdgeFilter.ALL_EDGES);
                    if (!snap.isValid() || snap.getQueryDistance() > tolerance) {
                        continue;
                    }
                    EdgeIteratorState edge = snap.getClosestEdge();
                    if (edge == null || !isParallel(edge, start, end)) {
                        continue;
                    }
                    EdgeScore score = scores.computeIfAbsent(
                            edge.getEdge(), ignored -> new EdgeScore());
                    score.hits++;
                    score.distanceSum += snap.getQueryDistance();
                }
            }
        }
        if (scores.isEmpty() || totalSamples == 0) {
            return new GeometryMatch(Set.of(), scores, 0d);
        }
        int matchedSamples = scores.values().stream().mapToInt(score -> score.hits).sum();
        double coverage = Math.min(1d, (double) matchedSamples / totalSamples);
        return new GeometryMatch(new LinkedHashSet<>(scores.keySet()), scores, coverage);
    }

    private boolean isParallel(EdgeIteratorState edge, double[] start, double[] end) {
        double cosLat = Math.cos(Math.toRadians((start[0] + end[0]) / 2));
        double segmentX = (end[1] - start[1]) * cosLat;
        double segmentY = end[0] - start[0];

        int base = edge.getBaseNode();
        int adj = edge.getAdjNode();
        double edgeX = (graph.getNodeAccess().getLon(adj) - graph.getNodeAccess().getLon(base)) * cosLat;
        double edgeY = graph.getNodeAccess().getLat(adj) - graph.getNodeAccess().getLat(base);

        double segmentLength = Math.hypot(segmentX, segmentY);
        double edgeLength = Math.hypot(edgeX, edgeY);
        if (segmentLength < 1e-12 || edgeLength < 1e-12) {
            return true;
        }
        double cosine = (segmentX * edgeX + segmentY * edgeY) / (segmentLength * edgeLength);
        return Math.abs(cosine) >= MIN_PARALLEL_COSINE;
    }

    private int applyToEdge(int edgeId, double[] restrictionValues,
                            List<String> overlayTags,
                            HeavyVehicleAttributesGraphStorage hgvStorage,
                            Map<String, DecimalEncodedValue> encodedValues,
                            boolean clearMissing) {
        boolean applied = false;

        if (hgvStorage != null) {
            double[] existing = new double[VehicleDimensionRestrictions.COUNT];
            hgvStorage.getEdgeRestrictionValues(edgeId, existing);
            boolean changed = false;
            for (String tag : overlayTags) {
                Integer index = RESTRICTION_INDEX.get(tag);
                if (index == null) {
                    continue;
                }
                if (restrictionValues[index] > 0 || clearMissing) {
                    existing[index] = restrictionValues[index];
                    changed = true;
                }
            }
            if (changed) {
                hgvStorage.setEdgeValue(edgeId, hgvStorage.getEdgeVehicleType(edgeId), existing);
                applied = true;
            }
        }

        for (Map.Entry<String, DecimalEncodedValue> entry : encodedValues.entrySet()) {
            int index = RESTRICTION_INDEX.get(entry.getKey());
            if (restrictionValues[index] > 0 || clearMissing) {
                entry.getValue().setDecimal(false, edgeId, graph.getEdgeAccess(), restrictionValues[index]);
                applied = true;
            }
        }
        return applied ? 1 : 0;
    }

    private int resolveNode(double lat, double lon, double snapRadius, LocationIndex locationIndex,
                            Map<Long, Integer> customNodes) {
        long key = coordinateKey(lat, lon);
        Integer cached = customNodes.get(key);
        if (cached != null) {
            return cached;
        }

        int snapped = findSnappedNode(lat, lon, snapRadius, locationIndex);
        if (snapped >= 0) {
            return snapped;
        }

        int node = graph.getNodes();
        graph.getNodeAccess().setNode(node, lat, lon);
        customNodes.put(key, node);
        return node;
    }

    private int resolveTopologyNode(String nodeKey, double lat, double lon, double snapRadius,
                                    LocationIndex locationIndex, Map<String, Integer> topologyNodes,
                                    Map<Long, Integer> customNodes) {
        Integer cached = topologyNodes.get(nodeKey);
        if (cached != null) {
            return cached;
        }

        int snapped = findSnappedNode(lat, lon, snapRadius, locationIndex);
        int node;
        if (snapped >= 0) {
            node = snapped;
        } else {
            node = graph.getNodes();
            graph.getNodeAccess().setNode(node, lat, lon);
        }
        topologyNodes.put(nodeKey, node);
        customNodes.putIfAbsent(coordinateKey(lat, lon), node);
        return node;
    }

    private int findSnappedNode(double lat, double lon, double snapRadius, LocationIndex locationIndex) {
        if (snapRadius <= 0 || locationIndex == null) {
            return -1;
        }
        Snap snap = locationIndex.findClosest(lat, lon, EdgeFilter.ALL_EDGES);
        if (!snap.isValid()) {
            return -1;
        }

        int candidate;
        if (snap.getSnappedPosition() == Snap.Position.TOWER) {
            candidate = snap.getClosestNode();
        } else {
            EdgeIteratorState edge = snap.getClosestEdge();
            if (edge == null) {
                return -1;
            }
            candidate = nearerNode(edge, lat, lon);
        }
        if (candidate < 0) {
            return -1;
        }

        double distance = DistanceCalcEarth.DIST_EARTH.calcDist(lat, lon,
                graph.getNodeAccess().getLat(candidate), graph.getNodeAccess().getLon(candidate));
        return distance <= snapRadius ? candidate : -1;
    }

    private int nearerNode(EdgeIteratorState edge, double lat, double lon) {
        int base = edge.getBaseNode();
        int adj = edge.getAdjNode();
        double baseDistance = DistanceCalcEarth.DIST_EARTH.calcDist(lat, lon,
                graph.getNodeAccess().getLat(base), graph.getNodeAccess().getLon(base));
        double adjDistance = DistanceCalcEarth.DIST_EARTH.calcDist(lat, lon,
                graph.getNodeAccess().getLat(adj), graph.getNodeAccess().getLon(adj));
        return baseDistance <= adjDistance ? base : adj;
    }

    private int createEdge(int from, int to, Map<String, String> tags, List<double[]> geometry) {
        List<double[]> effectiveGeometry = new ArrayList<>(geometry == null || geometry.size() < 2
                ? List.of(
                new double[]{graph.getNodeAccess().getLat(from), graph.getNodeAccess().getLon(from)},
                new double[]{graph.getNodeAccess().getLat(to), graph.getNodeAccess().getLon(to)})
                : geometry);

        effectiveGeometry.set(0, new double[]{
                graph.getNodeAccess().getLat(from), graph.getNodeAccess().getLon(from)});
        effectiveGeometry.set(effectiveGeometry.size() - 1, new double[]{
                graph.getNodeAccess().getLat(to), graph.getNodeAccess().getLon(to)});

        double distance = 0d;
        PointList pointList = new PointList(effectiveGeometry.size(), false);
        for (int i = 0; i < effectiveGeometry.size(); i++) {
            double[] point = effectiveGeometry.get(i);
            pointList.add(point[0], point[1]);
            if (i > 0) {
                double[] previous = effectiveGeometry.get(i - 1);
                distance += DistanceCalcEarth.DIST_EARTH.calcDist(
                        previous[0], previous[1], point[0], point[1]);
            }
        }
        distance = Math.max(0.001, distance);

        ReaderWay way = new ReaderWay(nextWayId--);
        tags.forEach(way::setTag);
        way.setTag("node_tags", Collections.emptyList());
        way.setTag("edge_distance", distance);
        way.setTag("point_list", pointList);

        Coordinate[] coordinates = coordinates(effectiveGeometry);
        if (processContext != null) {
            processContext.processWay(way, coordinates, Collections.emptyMap(), coordinates);
        }
        if (!osmParsers.acceptWay(way)) {
            LOGGER.debug("自定义路段未被任何 encoder 接受，tags={}", tags);
            return -1;
        }

        EdgeIteratorState edge = graph.edge(from, to).setDistance(distance);
        osmParsers.handleWayTags(edge.getEdge(), graph.getEdgeAccess(), way, osmParsers.createRelationFlags());
        if (pointList.size() > 2) {
            edge.setWayGeometry(pointList.shallowCopy(1, pointList.size() - 1, false));
        }
        if (processContext != null) {
            processContext.processEdge(way, edge, coordinates);
        }
        String name = tags.get("name");
        String roadId = tags.get(ROAD_ID_TAG);
        Map<String, KValue> keyValues = new LinkedHashMap<>();
        if (name != null && !name.isBlank()) {
            keyValues.put(Parameters.Details.STREET_NAME, new KValue(name));
        }
        if (roadId != null && !roadId.isBlank()) {
            keyValues.put(ROAD_ID_TAG, new KValue(roadId.trim()));
        }
        if (!keyValues.isEmpty()) {
            edge.setKeyValues(keyValues);
        }
        return edge.getEdge();
    }

    private Coordinate[] coordinates(List<double[]> geometry) {
        Coordinate[] coordinates = new Coordinate[geometry.size()];
        for (int i = 0; i < geometry.size(); i++) {
            double[] point = geometry.get(i);
            coordinates[i] = new Coordinate(point[1], point[0]);
        }
        return coordinates;
    }

    private void applyTurnRestrictions(List<TurnRestrictionSpec> specs,
                                       Map<String, Integer> topologyNodes,
                                       Map<Integer, List<Integer>> incidentEdges,
                                       Map<Long, List<Integer>> edgesBetweenNodes) {
        if (specs == null || specs.isEmpty()) {
            return;
        }
        if (graph.getTurnCostStorage() == null || osmParsers.getRestrictionTagParsers().isEmpty()) {
            LOGGER.warn("当前图未启用转向成本，忽略 {} 条转向限制", specs.size());
            return;
        }

        List<RestrictionTagParser> parsers = osmParsers.getRestrictionTagParsers();
        List<BooleanEncodedValue> encodedValues = parsers.stream()
                .map(RestrictionTagParser::getTurnRestrictionEnc)
                .toList();
        Map<RestrictionKey, BitSet> restrictions = new LinkedHashMap<>();
        for (TurnRestrictionSpec spec : specs) {
            Integer fromNode = resolveRestrictionNode(spec.fromNodeId(), topologyNodes);
            Integer viaNode = resolveRestrictionNode(spec.viaNodeId(), topologyNodes);
            Integer toNode = resolveRestrictionNode(spec.toNodeId(), topologyNodes);
            if (fromNode == null || viaNode == null || toNode == null) {
                LOGGER.warn("转向限制引用了未知节点，跳过: {} -> {} -> {}",
                        spec.fromNodeId(), spec.viaNodeId(), spec.toNodeId());
                continue;
            }
            List<Integer> fromEdges = edgesBetweenNodes.getOrDefault(
                    nodePairKey(fromNode, viaNode), List.of());
            List<Integer> toEdges = edgesBetweenNodes.getOrDefault(
                    nodePairKey(viaNode, toNode), List.of());
            if (fromEdges.isEmpty() || toEdges.isEmpty()) {
                LOGGER.warn("转向限制未找到对应道路边，跳过: {} -> {} -> {}",
                        spec.fromNodeId(), spec.viaNodeId(), spec.toNodeId());
                continue;
            }

            Map<String, Object> tags = new LinkedHashMap<>();
            tags.putAll(spec.tags());
            for (int parserIndex = 0; parserIndex < parsers.size(); parserIndex++) {
                RestrictionTagParser.Result result;
                try {
                    result = parsers.get(parserIndex).parseRestrictionTags(tags);
                } catch (OSMRestrictionException e) {
                    LOGGER.warn("无法解析转向限制 {} -> {} -> {}: {}",
                            spec.fromNodeId(), spec.viaNodeId(), spec.toNodeId(), e.getMessage());
                    continue;
                }
                if (result == null) {
                    continue;
                }
                if (result.getRestrictionType() == RestrictionType.NO) {
                    for (int fromEdge : fromEdges) {
                        for (int toEdge : toEdges) {
                            addRestriction(restrictions, parserIndex, parsers.size(),
                                    fromEdge, viaNode, toEdge);
                        }
                    }
                } else if (result.getRestrictionType() == RestrictionType.ONLY) {
                    Set<Integer> allowedEdges = new HashSet<>(toEdges);
                    for (int fromEdge : fromEdges) {
                        for (int candidate : incidentEdges.getOrDefault(viaNode, List.of())) {
                            if (candidate == fromEdge || allowedEdges.contains(candidate)) {
                                continue;
                            }
                            addRestriction(restrictions, parserIndex, parsers.size(),
                                    fromEdge, viaNode, candidate);
                        }
                    }
                }
            }
        }
        if (restrictions.isEmpty()) {
            LOGGER.info("转向限制数据未生成可应用的限制");
            return;
        }

        List<RestrictionSetter.Restriction> setters = new ArrayList<>(restrictions.size());
        List<BitSet> encodedBits = new ArrayList<>(restrictions.size());
        restrictions.forEach((key, bits) -> {
            setters.add(RestrictionSetter.createViaNodeRestriction(
                    key.fromEdge(), key.viaNode(), key.toEdge()));
            encodedBits.add(bits);
        });
        try {
            new RestrictionSetter(graph, encodedValues).setRestrictions(setters, encodedBits);
            LOGGER.info("已应用外部路网转向限制 {} 条", restrictions.size());
        } catch (RuntimeException e) {
            LOGGER.warn("应用转向限制失败，已跳过: {}", e.getMessage());
        }
    }

    private Integer resolveRestrictionNode(String nodeId, Map<String, Integer> topologyNodes) {
        Integer node = topologyNodes.get("id:" + nodeId);
        return node == null ? topologyNodes.get(nodeId) : node;
    }

    private void addRestriction(Map<RestrictionKey, BitSet> restrictions, int parserIndex,
                                int parserCount, int fromEdge, int viaNode, int toEdge) {
        RestrictionKey key = new RestrictionKey(fromEdge, viaNode, toEdge);
        BitSet bits = restrictions.computeIfAbsent(key, ignored -> new BitSet(parserCount));
        bits.set(parserIndex);
    }

    private long nodePairKey(int first, int second) {
        int minimum = Math.min(first, second);
        int maximum = Math.max(first, second);
        return ((long) minimum << 32) | (maximum & 0xFFFFFFFFL);
    }

    private Map<String, String> mergeTags(Map<String, String> defaultTags, Map<String, String> featureTags) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (defaultTags != null) {
            tags.putAll(defaultTags);
        }
        tags.putAll(featureTags);
        boolean routable = tags.keySet().stream().anyMatch(key ->
                "highway".equals(key) || "route".equals(key) || "railway".equals(key)
                        || "man_made".equals(key) || "waterway".equals(key));
        if (!routable) {
            tags.put("highway", "track");
        }
        return tags;
    }

    private LocationIndex buildLocationIndex(List<RoadFeature> features, double snapRadius) {
        double[] bounds = bounds(features, snapRadius);
        EdgeFilter bboxFilter = edge -> {
            int base = edge.getBaseNode();
            int adj = edge.getAdjNode();
            return inBounds(bounds,
                    graph.getNodeAccess().getLat(base), graph.getNodeAccess().getLon(base))
                    || inBounds(bounds,
                    graph.getNodeAccess().getLat(adj), graph.getNodeAccess().getLon(adj));
        };
        LocationIndexTree index = new LocationIndexTree(graph, new RAMDirectory());
        return index.prepareIndex(bboxFilter);
    }

    private boolean inBounds(double[] bounds, double lat, double lon) {
        return lat >= bounds[0] && lat <= bounds[1] && lon >= bounds[2] && lon <= bounds[3];
    }

    private double[] bounds(List<RoadFeature> features, double snapRadius) {
        double minLat = Double.MAX_VALUE;
        double maxLat = -Double.MAX_VALUE;
        double minLon = Double.MAX_VALUE;
        double maxLon = -Double.MAX_VALUE;
        for (RoadFeature feature : features) {
            for (List<double[]> line : feature.getLines()) {
                for (double[] point : line) {
                    minLat = Math.min(minLat, point[0]);
                    maxLat = Math.max(maxLat, point[0]);
                    minLon = Math.min(minLon, point[1]);
                    maxLon = Math.max(maxLon, point[1]);
                }
            }
        }
        double latMargin = snapRadius / METERS_PER_DEGREE + 0.001;
        double midLat = (minLat + maxLat) / 2;
        double lonMargin = snapRadius / (METERS_PER_DEGREE * Math.cos(Math.toRadians(midLat))) + 0.001;
        return new double[]{minLat - latMargin, maxLat + latMargin, minLon - lonMargin, maxLon + lonMargin};
    }

    private void close(LocationIndex locationIndex) {
        if (locationIndex != null) {
            locationIndex.close();
        }
    }

    private long coordinateKey(double lat, double lon) {
        long latKey = Math.round(lat * COORD_KEY_SCALE);
        long lonKey = Math.round(lon * COORD_KEY_SCALE);
        return (latKey << 32) | (lonKey & 0xFFFFFFFFL);
    }

    /**
     * 单次自定义路网导入的统计结果。
     */
    private record RestrictionKey(int fromEdge, int viaNode, int toEdge) {
    }

    private record OverlayMatch(double[] restrictionValues, Set<Integer> edgeIds) {
    }

    private record OverlayPlan(List<OverlayMatch> matches,
                               int unmatchedFeatures,
                               int ambiguousFeatures,
                               int skippedFeatures,
                               String matchStrategy,
                               double tolerance,
                               double minCoverage,
                               String onUnmatched,
                               String onAmbiguous,
                               String missingValuePolicy) {
        int matchedFeatures() {
            return matches.size();
        }
    }

    private record MatchSelection(Set<Integer> edgeIds,
                                  boolean ambiguous,
                                  String matchType,
                                  double coverage,
                                  Map<Integer, EdgeScore> scores) {
    }

    private record GeometryMatch(Set<Integer> edgeIds,
                                 Map<Integer, EdgeScore> scores,
                                 double coverage) {
    }

    private static final class EdgeScore {
        private int hits;
        private double distanceSum;

        double averageDistance() {
            return hits == 0 ? Double.MAX_VALUE : distanceSum / hits;
        }
    }

    public static final class OverlayPreview {
        private final boolean applicable;
        private final int featureCount;
        private final int matchedFeatures;
        private final int matchedEdges;
        private final int unmatchedFeatures;
        private final int ambiguousFeatures;
        private final String warning;

        public OverlayPreview(boolean applicable, int featureCount, int matchedFeatures,
                              int matchedEdges, int unmatchedFeatures,
                              int ambiguousFeatures, String warning) {
            this.applicable = applicable;
            this.featureCount = featureCount;
            this.matchedFeatures = matchedFeatures;
            this.matchedEdges = matchedEdges;
            this.unmatchedFeatures = unmatchedFeatures;
            this.ambiguousFeatures = ambiguousFeatures;
            this.warning = warning;
        }

        public boolean isApplicable() {
            return applicable;
        }

        public int getFeatureCount() {
            return featureCount;
        }

        public int getMatchedFeatures() {
            return matchedFeatures;
        }

        public int getMatchedEdges() {
            return matchedEdges;
        }

        public int getUnmatchedFeatures() {
            return unmatchedFeatures;
        }

        public int getAmbiguousFeatures() {
            return ambiguousFeatures;
        }

        public String getWarning() {
            return warning;
        }
    }

    public static final class ImportSummary {
        private final String mode;
        private final int nodesAdded;
        private final int edgesAdded;
        private final int matchedFeatures;
        private final int matchedEdges;
        private final int skipped;
        private final int unmatchedFeatures;
        private final int ambiguousFeatures;

        public ImportSummary(String mode, int nodesAdded, int edgesAdded,
                             int matchedFeatures, int matchedEdges, int skipped) {
            this(mode, nodesAdded, edgesAdded, matchedFeatures, matchedEdges, skipped, 0, 0);
        }

        public ImportSummary(String mode, int nodesAdded, int edgesAdded,
                             int matchedFeatures, int matchedEdges, int skipped,
                             int unmatchedFeatures, int ambiguousFeatures) {
            this.mode = mode == null ? "add" : mode;
            this.nodesAdded = nodesAdded;
            this.edgesAdded = edgesAdded;
            this.matchedFeatures = matchedFeatures;
            this.matchedEdges = matchedEdges;
            this.skipped = skipped;
            this.unmatchedFeatures = unmatchedFeatures;
            this.ambiguousFeatures = ambiguousFeatures;
        }

        public String getMode() {
            return mode;
        }

        public int getNodesAdded() {
            return nodesAdded;
        }

        public int getEdgesAdded() {
            return edgesAdded;
        }

        public int getMatchedFeatures() {
            return matchedFeatures;
        }

        public int getMatchedEdges() {
            return matchedEdges;
        }

        public int getSkipped() {
            return skipped;
        }

        public int getUnmatchedFeatures() {
            return unmatchedFeatures;
        }

        public int getAmbiguousFeatures() {
            return ambiguousFeatures;
        }
    }
}
