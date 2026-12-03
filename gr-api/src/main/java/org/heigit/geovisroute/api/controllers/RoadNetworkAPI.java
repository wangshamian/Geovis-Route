package org.heigit.geovisroute.api.controllers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.heigit.geovisroute.routing.roadnetwork.RoadNetworkNotFoundException;
import org.heigit.geovisroute.routing.roadnetwork.RoadNetworkStore;
import org.heigit.geovisroute.routing.roadnetwork.RoadNetworkVersion;
import org.heigit.geovisroute.routing.roadnetwork.RoadNetworkVersionRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 路网版本管理接口：草稿创建、校验、发布、激活与回滚。
 */
@RestController
@Tag(name = "Road Network Management",
        description = "管理不可变的自定义路网源版本，并控制建图时使用的激活版本")
@RequestMapping("/road-networks")
public class RoadNetworkAPI {
    private static final Logger LOGGER = LoggerFactory.getLogger(RoadNetworkAPI.class);
    private final RoadNetworkStore store;

    public RoadNetworkAPI(
            @Value("${ors.engine.road_network_store_dir:./road-networks}") String storeDirectory) {
        this.store = new RoadNetworkStore(Path.of(storeDirectory));
    }

    @Operation(summary = "列出路网")
    @GetMapping(produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> listNetworks() {
        return ResponseEntity.ok(Map.of("networks", store.listNetworks()));
    }

    @Operation(summary = "创建路网版本",
            description = "把服务端 GeoJSON 文件复制进版本目录并立即执行校验；有错误时版本保持 DRAFT。")
    @PostMapping(value = "/{networkId}/versions", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> createVersion(@PathVariable String networkId,
                                           @RequestBody RoadNetworkVersionRequest request) {
        try {
            return ResponseEntity.accepted().body(store.createVersion(networkId, request));
        } catch (RoadNetworkNotFoundException e) {
            return error(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("创建路网版本失败", e);
        }
    }

    @Operation(summary = "上传路网数据并创建版本",
            description = "支持 OSM/PBF、Shapefile、GeoJSON、GeoPackage 和 CSV；metadata 中每个来源的 file 字段对应上传文件名。")
    @PostMapping(value = "/{networkId}/versions/upload",
            consumes = "multipart/form-data",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> createVersionFromUpload(
            @PathVariable String networkId,
            @RequestPart("metadata") RoadNetworkVersionRequest request,
            @RequestPart("files") List<MultipartFile> files) {
        Path uploadDirectory = null;
        try {
            if (files == null || files.isEmpty()) {
                return error(400, "至少需要上传一个路网数据文件");
            }
            if (request == null || request.getSources() == null || request.getSources().isEmpty()) {
                return error(400, "metadata.sources 不能为空");
            }
            uploadDirectory = Files.createTempDirectory("road-network-upload-");
            Map<String, Path> uploadedFiles = storeUploads(files, uploadDirectory);

            for (var source : request.getSources()) {
                if (source == null || source.getFile() == null) {
                    continue;
                }
                String requestedName = Path.of(source.getFile()).getFileName().toString();
                Path uploaded = uploadedFiles.get(requestedName);
                if (uploaded == null) {
                    return error(400, "metadata 引用的上传文件不存在: " + requestedName);
                }
                source.setFile(uploaded.toString());
                if (source.getNodesFile() != null && !source.getNodesFile().isBlank()) {
                    String nodesName = Path.of(source.getNodesFile()).getFileName().toString();
                    Path uploadedNodes = uploadedFiles.get(nodesName);
                    if (uploadedNodes == null) {
                        return error(400, "metadata 引用的节点文件不存在: " + nodesName);
                    }
                    source.setNodesFile(uploadedNodes.toString());
                }
                if (source.getTurnRestrictionsFile() != null
                        && !source.getTurnRestrictionsFile().isBlank()) {
                    String restrictionsName = Path.of(source.getTurnRestrictionsFile())
                            .getFileName().toString();
                    Path uploadedRestrictions = uploadedFiles.get(restrictionsName);
                    if (uploadedRestrictions == null) {
                        return error(400, "metadata 引用的转向限制文件不存在: " + restrictionsName);
                    }
                    source.setTurnRestrictionsFile(uploadedRestrictions.toString());
                }
            }
            return ResponseEntity.accepted().body(store.createVersion(networkId, request));
        } catch (RoadNetworkNotFoundException e) {
            return error(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IOException e) {
            return internalError("保存上传文件失败", new IllegalStateException(e));
        } catch (RuntimeException e) {
            return internalError("创建路网版本失败", e);
        } finally {
            deleteRecursively(uploadDirectory);
        }
    }

    @Operation(summary = "列出路网版本")
    @GetMapping(value = "/{networkId}/versions", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> listVersions(@PathVariable String networkId) {
        try {
            return ResponseEntity.ok(Map.of("versions", store.listVersions(networkId)));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("读取路网版本失败", e);
        }
    }

    @Operation(summary = "读取路网版本")
    @GetMapping(value = "/{networkId}/versions/{versionId}",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> getVersion(@PathVariable String networkId,
                                        @PathVariable String versionId) {
        try {
            return store.findVersion(networkId, versionId)
                    .<ResponseEntity<?>>map(ResponseEntity::ok)
                    .orElseGet(() -> error(404, "路网版本不存在: " + versionId));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("读取路网版本失败", e);
        }
    }

    @Operation(summary = "校验路网版本")
    @PostMapping(value = "/{networkId}/versions/{versionId}/validate",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> validateVersion(@PathVariable String networkId,
                                             @PathVariable String versionId) {
        try {
            return ResponseEntity.ok(store.validateVersion(networkId, versionId));
        } catch (RoadNetworkNotFoundException e) {
            return error(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return error(409, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("校验路网版本失败", e);
        }
    }

    @Operation(summary = "发布路网版本",
            description = "发布通过校验的版本；activate=true 时同时切换当前激活版本，下次建图使用该版本。")
    @PostMapping(value = "/{networkId}/versions/{versionId}/publish",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> publishVersion(
            @PathVariable String networkId,
            @PathVariable String versionId,
            @RequestParam(defaultValue = "true") boolean activate) {
        try {
            return ResponseEntity.ok(store.publishVersion(networkId, versionId, activate));
        } catch (RoadNetworkNotFoundException e) {
            return error(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return error(409, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("发布路网版本失败", e);
        }
    }

    @Operation(summary = "激活或回滚到已发布版本")
    @PostMapping(value = "/{networkId}/versions/{versionId}/activate",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> activateVersion(@PathVariable String networkId,
                                             @PathVariable String versionId) {
        try {
            return ResponseEntity.ok(store.activateVersion(networkId, versionId));
        } catch (RoadNetworkNotFoundException e) {
            return error(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return error(409, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("激活路网版本失败", e);
        }
    }

    @Operation(summary = "读取当前激活版本")
    @GetMapping(value = "/{networkId}/active", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> getActiveVersion(@PathVariable String networkId) {
        try {
            return store.findActiveVersion(networkId)
                    .<ResponseEntity<?>>map(ResponseEntity::ok)
                    .orElseGet(() -> error(404, "路网没有激活版本: " + networkId));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("读取激活路网版本失败", e);
        }
    }

    @Operation(summary = "读取当前激活版本将导入的建图来源")
    @GetMapping(value = "/{networkId}/active/sources",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> getActiveSources(@PathVariable String networkId) {
        try {
            List<Map<String, Object>> sources = store.resolveActiveSources(networkId).stream()
                    .map(source -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("file", source.getFile());
                        item.put("mode", source.getMode());
                        item.put("snap_radius", source.getSnapRadius());
                        item.put("match_tolerance", source.getMatchTolerance());
                        item.put("match_strategy", source.getMatchStrategy());
                        item.put("stable_id_column", source.getStableIdColumn());
                        item.put("min_match_coverage", source.getMinMatchCoverage());
                        item.put("on_unmatched", source.getOnUnmatched());
                        item.put("on_ambiguous", source.getOnAmbiguous());
                        item.put("missing_value_policy", source.getMissingValuePolicy());
                        item.put("overlay_tags", source.getOverlayTags());
                        item.put("tags", source.getTags());
                        return item;
                    })
                    .toList();
            return ResponseEntity.ok(Map.of("sources", sources));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return error(404, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("读取激活路网来源失败", e);
        }
    }

    @Operation(summary = "读取版本内的 GeoJSON 来源")
    @GetMapping(value = "/{networkId}/versions/{versionId}/sources/{sourceId}",
            produces = "application/geo+json;charset=UTF-8")
    public ResponseEntity<?> getSourceFile(@PathVariable String networkId,
                                           @PathVariable String versionId,
                                           @PathVariable String sourceId) {
        try {
            Path sourceFile = store.findSourceFile(networkId, versionId, sourceId);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/geo+json"))
                    .body(new FileSystemResource(sourceFile));
        } catch (RoadNetworkNotFoundException e) {
            return error(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (RuntimeException e) {
            return internalError("读取路网来源失败", e);
        }
    }

    private ResponseEntity<Map<String, Object>> internalError(String message, RuntimeException e) {
        LOGGER.error(message, e);
        return error(500, message + ": " + e.getMessage());
    }

    private Map<String, Path> storeUploads(List<MultipartFile> files, Path uploadDirectory)
            throws IOException {
        Map<String, Path> uploadedFiles = new HashMap<>();
        int index = 0;
        for (MultipartFile multipartFile : files) {
            index++;
            if (multipartFile == null || multipartFile.isEmpty()) {
                throw new IllegalArgumentException("上传文件不能为空: files[" + (index - 1) + "]");
            }
            String originalName = Path.of(multipartFile.getOriginalFilename() == null
                            ? "source-" + index + ".geojson"
                            : multipartFile.getOriginalFilename())
                    .getFileName().toString();
            if (uploadedFiles.containsKey(originalName)) {
                throw new IllegalArgumentException("上传文件名重复: " + originalName);
            }
            Path target = uploadDirectory.resolve(String.format("%03d-", index) + originalName)
                    .normalize();
            if (!target.startsWith(uploadDirectory.normalize())) {
                throw new IllegalArgumentException("非法上传文件名: " + originalName);
            }
            multipartFile.transferTo(target);
            uploadedFiles.put(originalName, target);
        }
        return uploadedFiles;
    }

    private void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    LOGGER.debug("临时上传文件清理失败: {}", path);
                }
            });
        } catch (IOException e) {
            LOGGER.debug("临时上传目录清理失败: {}", directory, e);
        }
    }

    private ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
