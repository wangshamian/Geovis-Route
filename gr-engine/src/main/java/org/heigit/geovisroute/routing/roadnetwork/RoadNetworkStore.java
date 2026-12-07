package org.heigit.geovisroute.routing.roadnetwork;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.heigit.geovisroute.config.profile.CustomRoadSourceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Filesystem-backed repository for immutable custom road network versions.
 * <p>
 * Source files are copied into the version directory during creation. Publishing and
 * activation only move a small active-version pointer, so rollback does not rewrite data.
 */
public class RoadNetworkStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(RoadNetworkStore.class);
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final DateTimeFormatter VERSION_TIME = DateTimeFormatter
            .ofPattern("yyyyMMdd'T'HHmmssSSS'Z'")
            .withZone(ZoneOffset.UTC);
    private static final String MANIFEST_FILE = "manifest.json";
    private static final String ACTIVE_VERSION_FILE = "active-version";
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private final Path baseDirectory;
    private final RoadNetworkValidator validator;

    public RoadNetworkStore(Path baseDirectory) {
        this(baseDirectory, new RoadNetworkValidator());
    }

    RoadNetworkStore(Path baseDirectory, RoadNetworkValidator validator) {
        this.baseDirectory = baseDirectory.toAbsolutePath().normalize();
        this.validator = validator;
    }

    public synchronized RoadNetworkVersion createVersion(String networkId,
                                                         RoadNetworkVersionRequest request) {
        Path networkDirectory = networkDirectory(networkId);
        if (request == null || request.getSources() == null || request.getSources().isEmpty()) {
            throw new IllegalArgumentException("sources 不能为空");
        }

        String versionId = VERSION_TIME.format(Instant.now()) + "-"
                + UUID.randomUUID().toString().substring(0, 8);
        Path versionsDirectory = networkDirectory.resolve("versions");
        Path temporaryDirectory = versionsDirectory.resolve(".tmp-" + versionId);
        Path finalDirectory = versionsDirectory.resolve(versionId);

        try {
            Files.createDirectories(temporaryDirectory.resolve("sources"));
            RoadNetworkVersion version = new RoadNetworkVersion();
            version.setNetworkId(networkId);
            version.setVersionId(versionId);
            version.setDescription(request.getDescription());
            version.setCreatedAt(Instant.now().toString());
            version.setRequiresGraphRebuild(true);

            int index = 0;
            for (CustomRoadSourceProperties requestedSource : request.getSources()) {
                index++;
                version.getSources().add(copySource(requestedSource, index, temporaryDirectory));
            }

            RoadNetworkValidationReport report = validator.validate(temporaryDirectory, version);
            version.setValidation(report);
            version.setValidatedAt(report.getValidatedAt());
            version.setStatus(report.isValid()
                    ? RoadNetworkVersionStatus.READY
                    : RoadNetworkVersionStatus.DRAFT);
            version.setManifestSha256(null);
            writeManifest(temporaryDirectory, version);
            moveAtomically(temporaryDirectory, finalDirectory);

            RoadNetworkVersion stored = readVersion(finalDirectory);
            LOGGER.info("已创建路网版本 {}/{}，状态={}，来源={}，错误={}，警告={}",
                    networkId, versionId, stored.getStatus(), stored.getSources().size(),
                    report.getErrorCount(), report.getWarningCount());
            return stored;
        } catch (IOException e) {
            deleteQuietly(temporaryDirectory);
            throw new IllegalStateException("创建路网版本失败: " + versionId, e);
        } catch (RuntimeException e) {
            deleteQuietly(temporaryDirectory);
            throw e;
        }
    }

    public synchronized RoadNetworkVersion validateVersion(String networkId, String versionId) {
        Path versionDirectory = versionDirectory(networkId, versionId);
        RoadNetworkVersion version = requireVersion(versionDirectory);
        if (version.getStatus() == RoadNetworkVersionStatus.PUBLISHED) {
            throw new IllegalStateException("已发布版本不可重新校验，请创建新版本");
        }

        RoadNetworkValidationReport report = validator.validate(versionDirectory, version);
        version.setValidation(report);
        version.setValidatedAt(report.getValidatedAt());
        version.setStatus(report.isValid()
                ? RoadNetworkVersionStatus.READY
                : RoadNetworkVersionStatus.DRAFT);
        writeManifest(versionDirectory, version);
        return version;
    }

    public synchronized RoadNetworkVersion publishVersion(String networkId, String versionId,
                                                          boolean activate) {
        Path versionDirectory = versionDirectory(networkId, versionId);
        RoadNetworkVersion version = requireVersion(versionDirectory);
        if (version.getValidation() == null || !version.getValidation().isValid()) {
            throw new IllegalStateException("版本未通过校验，不能发布");
        }
        if (version.getStatus() == RoadNetworkVersionStatus.DRAFT) {
            throw new IllegalStateException("草稿版本不能直接发布，请先校验");
        }

        version.setStatus(RoadNetworkVersionStatus.PUBLISHED);
        if (version.getPublishedAt() == null) {
            version.setPublishedAt(Instant.now().toString());
        }
        version.setRequiresGraphRebuild(true);
        writeManifest(versionDirectory, version);
        if (activate) {
            writeActiveVersion(networkId, versionId);
            version.setActive(true);
        }
        return version;
    }

    public synchronized RoadNetworkVersion activateVersion(String networkId, String versionId) {
        Path versionDirectory = versionDirectory(networkId, versionId);
        RoadNetworkVersion version = requireVersion(versionDirectory);
        if (version.getStatus() != RoadNetworkVersionStatus.PUBLISHED) {
            throw new IllegalStateException("只能激活已发布版本");
        }
        writeActiveVersion(networkId, versionId);
        version.setActive(true);
        version.setRequiresGraphRebuild(true);
        return version;
    }

    public synchronized List<String> listNetworks() {
        Path networksDirectory = baseDirectory.resolve("networks");
        if (!Files.isDirectory(networksDirectory)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(networksDirectory)) {
            for (Path path : stream) {
                if (Files.isDirectory(path) && SAFE_ID.matcher(path.getFileName().toString()).matches()) {
                    result.add(path.getFileName().toString());
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取路网列表失败", e);
        }
        result.sort(String::compareTo);
        return result;
    }

    public synchronized List<RoadNetworkVersion> listVersions(String networkId) {
        Path versionsDirectory = networkDirectory(networkId).resolve("versions");
        if (!Files.isDirectory(versionsDirectory)) {
            return List.of();
        }

        String activeVersionId = getActiveVersionId(networkId).orElse(null);
        List<RoadNetworkVersion> versions = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(versionsDirectory)) {
            for (Path path : stream) {
                if (!Files.isDirectory(path) || path.getFileName().toString().startsWith(".")) {
                    continue;
                }
                try {
                    RoadNetworkVersion version = readVersion(path);
                    version.setActive(version.getVersionId().equals(activeVersionId));
                    versions.add(version);
                } catch (RuntimeException e) {
                    LOGGER.warn("跳过损坏的路网版本 {}: {}", path, e.getMessage());
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取路网版本列表失败", e);
        }
        versions.sort(Comparator.comparing(RoadNetworkVersion::getCreatedAt).reversed());
        return versions;
    }

    public synchronized Optional<RoadNetworkVersion> findVersion(String networkId, String versionId) {
        Path versionDirectory = versionDirectory(networkId, versionId);
        if (!Files.isDirectory(versionDirectory)) {
            return Optional.empty();
        }
        RoadNetworkVersion version = readVersion(versionDirectory);
        version.setActive(version.getVersionId().equals(getActiveVersionId(networkId).orElse(null)));
        return Optional.of(version);
    }

    public synchronized Optional<RoadNetworkVersion> findActiveVersion(String networkId) {
        return getActiveVersionId(networkId).flatMap(versionId -> findVersion(networkId, versionId));
    }

    public synchronized Path findSourceFile(String networkId, String versionId, String sourceId) {
        Path versionDirectory = versionDirectory(networkId, versionId);
        RoadNetworkVersion version = requireVersion(versionDirectory);
        RoadNetworkVersion.Source source = version.getSources().stream()
                .filter(candidate -> sourceId.equals(candidate.getSourceId()))
                .findFirst()
                .orElseThrow(() -> new RoadNetworkNotFoundException(
                        "路网来源不存在: " + networkId + "/" + versionId + "/" + sourceId));
        Path sourceFile = versionDirectory.resolve(source.getStoredFile()).normalize();
        if (!sourceFile.startsWith(versionDirectory.normalize()) || !Files.isRegularFile(sourceFile)) {
            throw new RoadNetworkNotFoundException("路网来源文件不存在: " + sourceId);
        }
        return sourceFile;
    }

    public synchronized List<CustomRoadSourceProperties> resolveActiveSources(String networkId) {
        RoadNetworkVersion active = findActiveVersion(networkId)
                .orElseThrow(() -> new IllegalStateException("路网没有激活版本: " + networkId));
        Path directory = versionDirectory(networkId, active.getVersionId());
        List<CustomRoadSourceProperties> result = new ArrayList<>();
        for (RoadNetworkVersion.Source source : active.getSources()) {
            CustomRoadSourceProperties config = new CustomRoadSourceProperties();
            config.setFile(directory.resolve(source.getStoredFile()).normalize().toString());
            config.setMode(source.getMode());
            config.setExistingRoadStrategy(source.getExistingRoadStrategy());
            config.setSnapRadius(source.getSnapRadius());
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
            if (source.getTags() != null) {
                config.setTags(new java.util.LinkedHashMap<>(source.getTags()));
            }
            applyReaderOptions(config, source.getReaderOptions());
            result.add(config);
        }
        return result;
    }

    private RoadNetworkVersion.Source copySource(CustomRoadSourceProperties requestedSource,
                                                 int index, Path temporaryDirectory)
            throws IOException {
        if (requestedSource == null || requestedSource.getFile() == null
                || requestedSource.getFile().isBlank()) {
            throw new IllegalArgumentException("sources[" + (index - 1) + "].file 不能为空");
        }

        Path sourceFile = Path.of(requestedSource.getFile()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(sourceFile)) {
            throw new IllegalArgumentException("自定义路网文件不存在: " + sourceFile);
        }

        String suffix = extension(sourceFile.getFileName().toString());
        String storedFile = "sources/" + String.format(Locale.ROOT, "%03d", index) + suffix;
        Path target = temporaryDirectory.resolve(storedFile).normalize();
        if (!target.startsWith(temporaryDirectory.normalize())) {
            throw new IllegalArgumentException("非法路网来源路径");
        }
        Files.copy(sourceFile, target, StandardCopyOption.REPLACE_EXISTING);

        RoadNetworkVersion.Source source = new RoadNetworkVersion.Source();
        source.setSourceId("source-" + index);
        source.setOriginalFile(sourceFile.toString());
        source.setStoredFile(storedFile);
        source.setSha256(sha256(target));
        source.setSizeBytes(Files.size(target));
        source.setMode(requestedSource.getMode() == null ? "add" : requestedSource.getMode());
        source.setExistingRoadStrategy(requestedSource.getExistingRoadStrategy());
        source.setSnapRadius(requestedSource.getSnapRadius());
        source.setMatchTolerance(requestedSource.getMatchTolerance());
        source.setMatchStrategy(requestedSource.getMatchStrategy());
        source.setStableIdColumn(requestedSource.getStableIdColumn());
        source.setMinMatchCoverage(requestedSource.getMinMatchCoverage());
        source.setOnUnmatched(requestedSource.getOnUnmatched());
        source.setOnAmbiguous(requestedSource.getOnAmbiguous());
        source.setMissingValuePolicy(requestedSource.getMissingValuePolicy());
        source.setOverlayTags(requestedSource.getOverlayTags() == null
                ? null
                : new ArrayList<>(requestedSource.getOverlayTags()));
        source.setTags(requestedSource.getTags() == null
                ? null
                : new java.util.LinkedHashMap<>(requestedSource.getTags()));
        source.setReaderOptions(readerOptions(requestedSource));
        copyAuxiliarySources(requestedSource, sourceFile, temporaryDirectory, index, source);
        return source;
    }

    private void copyAuxiliarySources(CustomRoadSourceProperties requestedSource, Path sourceFile,
                                      Path temporaryDirectory, int index,
                                      RoadNetworkVersion.Source storedSource) throws IOException {
        String suffix = extension(sourceFile.getFileName().toString());
        if (".shp".equals(suffix)) {
            for (String sidecar : List.of(".dbf", ".shx", ".prj", ".cpg", ".qix", ".sbn", ".sbx")) {
                Path sourceSidecar = Path.of(replaceExtension(sourceFile.toString(), sidecar));
                if (Files.isRegularFile(sourceSidecar)) {
                    Path target = temporaryDirectory.resolve("sources")
                            .resolve(String.format(Locale.ROOT, "%03d", index) + sidecar);
                    Files.copy(sourceSidecar, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }

        Map<String, Object> options = storedSource.getReaderOptions();
        if (options == null) {
            options = new java.util.LinkedHashMap<>();
            storedSource.setReaderOptions(options);
        }
        if (requestedSource.getNodesFile() != null && !requestedSource.getNodesFile().isBlank()) {
            Path nodesFile = Path.of(requestedSource.getNodesFile());
            if (!nodesFile.isAbsolute()) {
                nodesFile = sourceFile.getParent().resolve(nodesFile).normalize();
            }
            if (!Files.isRegularFile(nodesFile)) {
                throw new IllegalArgumentException("CSV 节点文件不存在: " + nodesFile);
            }
            String nodesSuffix = extension(nodesFile.getFileName().toString());
            String storedName = String.format(Locale.ROOT, "%03d-nodes", index) + nodesSuffix;
            Path target = temporaryDirectory.resolve("sources").resolve(storedName);
            Files.copy(nodesFile, target, StandardCopyOption.REPLACE_EXISTING);
            options.put("nodes_file", storedName);
        }

        if (requestedSource.getTurnRestrictionsFile() != null
                && !requestedSource.getTurnRestrictionsFile().isBlank()) {
            Path restrictionsFile = Path.of(requestedSource.getTurnRestrictionsFile());
            if (!restrictionsFile.isAbsolute()) {
                restrictionsFile = sourceFile.getParent().resolve(restrictionsFile).normalize();
            }
            if (!Files.isRegularFile(restrictionsFile)) {
                throw new IllegalArgumentException("转向限制文件不存在: " + restrictionsFile);
            }
            String restrictionsSuffix = extension(restrictionsFile.getFileName().toString());
            String storedName = String.format(Locale.ROOT, "%03d-turn-restrictions", index)
                    + restrictionsSuffix;
            Path target = temporaryDirectory.resolve("sources").resolve(storedName);
            Files.copy(restrictionsFile, target, StandardCopyOption.REPLACE_EXISTING);
            options.put("turn_restrictions_file", storedName);
        }
    }

    private String replaceExtension(String fileName, String extension) {
        int dot = fileName.lastIndexOf('.');
        return (dot < 0 ? fileName : fileName.substring(0, dot)) + extension;
    }

    private Map<String, Object> readerOptions(CustomRoadSourceProperties source) {
        Map<String, Object> options = new java.util.LinkedHashMap<>();
        putOption(options, "format", source.getFormat());
        putOption(options, "layer", source.getLayer());
        putOption(options, "nodes_file", source.getNodesFile());
        putOption(options, "endpoint_snap_tolerance", source.getEndpointSnapTolerance());
        putOption(options, "intersection_tolerance", source.getIntersectionTolerance());
        putOption(options, "split_intersections", source.getSplitIntersections());
        putOption(options, "turn_restrictions_file", source.getTurnRestrictionsFile());
        putOption(options, "delimiter", source.getDelimiter());
        putOption(options, "charset", source.getCharset());
        putOption(options, "from_node_column", source.getFromNodeColumn());
        putOption(options, "to_node_column", source.getToNodeColumn());
        putOption(options, "geometry_column", source.getGeometryColumn());
        putOption(options, "node_id_column", source.getNodeIdColumn());
        putOption(options, "longitude_column", source.getLongitudeColumn());
        putOption(options, "latitude_column", source.getLatitudeColumn());
        putOption(options, "road_class_column", source.getRoadClassColumn());
        putOption(options, "speed_column", source.getSpeedColumn());
        putOption(options, "direction_column", source.getDirectionColumn());
        putOption(options, "access_column", source.getAccessColumn());
        putOption(options, "name_column", source.getNameColumn());
        putOption(options, "stable_id_column", source.getStableIdColumn());
        if (source.getPropertyMapping() != null && !source.getPropertyMapping().isEmpty()) {
            options.put("property_mapping", new java.util.LinkedHashMap<>(source.getPropertyMapping()));
        }
        return options;
    }

    private void applyReaderOptions(CustomRoadSourceProperties config, Map<String, Object> options) {
        if (options == null || options.isEmpty()) {
            return;
        }
        config.setFormat(option(options, "format"));
        config.setLayer(option(options, "layer"));
        config.setNodesFile(option(options, "nodes_file"));
        String endpointTolerance = option(options, "endpoint_snap_tolerance");
        if (endpointTolerance != null) {
            config.setEndpointSnapTolerance(Double.valueOf(endpointTolerance));
        }
        String intersectionTolerance = option(options, "intersection_tolerance");
        if (intersectionTolerance != null) {
            config.setIntersectionTolerance(Double.valueOf(intersectionTolerance));
        }
        String splitIntersections = option(options, "split_intersections");
        if (splitIntersections != null) {
            config.setSplitIntersections(Boolean.parseBoolean(splitIntersections));
        }
        config.setTurnRestrictionsFile(option(options, "turn_restrictions_file"));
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
    }

    private void putOption(Map<String, Object> options, String key, Object value) {
        if (value != null) {
            options.put(key, value);
        }
    }

    private String option(Map<String, Object> options, String key) {
        Object value = options.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private RoadNetworkVersion requireVersion(Path versionDirectory) {
        if (!Files.isDirectory(versionDirectory)) {
            throw new RoadNetworkNotFoundException("路网版本不存在: " + versionDirectory.getFileName());
        }
        return readVersion(versionDirectory);
    }

    private RoadNetworkVersion readVersion(Path versionDirectory) {
        Path manifest = versionDirectory.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifest)) {
            throw new IllegalStateException("路网版本缺少 manifest.json: " + versionDirectory);
        }
        try {
            RoadNetworkVersion version = MAPPER.readValue(manifest.toFile(), RoadNetworkVersion.class);
            version.setManifestSha256(sha256(manifest));
            return version;
        } catch (IOException e) {
            throw new IllegalStateException("读取路网版本清单失败: " + manifest, e);
        }
    }

    private void writeManifest(Path versionDirectory, RoadNetworkVersion version) {
        try {
            Path target = versionDirectory.resolve(MANIFEST_FILE);
            Path temporary = versionDirectory.resolve(MANIFEST_FILE + ".tmp");
            MAPPER.writeValue(temporary.toFile(), version);
            moveAtomically(temporary, target);
            version.setManifestSha256(sha256(target));
        } catch (IOException e) {
            throw new IllegalStateException("写入路网版本清单失败: " + version.getVersionId(), e);
        }
    }

    private Optional<String> getActiveVersionId(String networkId) {
        Path pointer = networkDirectory(networkId).resolve(ACTIVE_VERSION_FILE);
        if (!Files.isRegularFile(pointer)) {
            return Optional.empty();
        }
        try {
            String versionId = Files.readString(pointer).trim();
            return versionId.isBlank() ? Optional.empty() : Optional.of(versionId);
        } catch (IOException e) {
            throw new IllegalStateException("读取当前路网版本失败: " + pointer, e);
        }
    }

    private void writeActiveVersion(String networkId, String versionId) {
        Path networkDirectory = networkDirectory(networkId);
        Path target = networkDirectory.resolve(ACTIVE_VERSION_FILE);
        Path temporary = networkDirectory.resolve(ACTIVE_VERSION_FILE + ".tmp");
        try {
            Files.createDirectories(networkDirectory);
            Files.writeString(temporary, versionId);
            moveAtomically(temporary, target);
            LOGGER.info("已激活路网版本 {}/{}", networkId, versionId);
        } catch (IOException e) {
            throw new IllegalStateException("激活路网版本失败: " + networkId + "/" + versionId, e);
        }
    }

    private Path networkDirectory(String networkId) {
        validateId(networkId, "networkId");
        return baseDirectory.resolve("networks").resolve(networkId);
    }

    private Path versionDirectory(String networkId, String versionId) {
        validateId(versionId, "versionId");
        return networkDirectory(networkId).resolve("versions").resolve(versionId);
    }

    private void validateId(String id, String field) {
        if (id == null || !SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(field
                    + " 只能包含字母、数字、点、下划线和连字符，长度不超过 128");
        }
    }

    private void moveAtomically(Path source, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return ".geojson";
        }
        String extension = fileName.substring(dot).toLowerCase(Locale.ROOT);
        return extension.matches("\\.[a-z0-9]{1,8}") ? extension : ".geojson";
    }

    private void deleteQuietly(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (var paths = Files.walk(path)) {
            paths.sorted(Comparator.reverseOrder()).forEach(candidate -> {
                try {
                    Files.deleteIfExists(candidate);
                } catch (IOException ignored) {
                    // Best-effort cleanup of an unpublished temporary directory.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of an unpublished temporary directory.
        }
    }
}
