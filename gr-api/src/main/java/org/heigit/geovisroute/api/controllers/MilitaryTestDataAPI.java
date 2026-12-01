package org.heigit.geovisroute.api.controllers;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 只读发布军车越野测试数据，供 Cesium 地图测试页加载栅格预览和 GeoJSON。
 */
@RestController
@RequestMapping("/offroad/test-dataset")
public class MilitaryTestDataAPI {
    private final Path root;

    public MilitaryTestDataAPI(
            @Value("${ors.offroad.military_test_data_path:./data/military-offroad}") String configuredRoot) {
        Path configuredPath = Paths.get(configuredRoot);
        Path resolved = configuredPath.toAbsolutePath().normalize();
        if (!configuredPath.isAbsolute() && !Files.exists(resolved)) {
            Path fromParent = Paths.get("..").resolve(configuredPath).toAbsolutePath().normalize();
            if (Files.exists(fromParent)) {
                resolved = fromParent;
            }
        }
        this.root = resolved;
    }

    @GetMapping(value = "/manifest", produces = "application/json;charset=UTF-8")
    public ResponseEntity<Resource> manifest() {
        return resolve("manifest.json");
    }

    @GetMapping("/**")
    public ResponseEntity<Resource> file(HttpServletRequest request) {
        String prefix = "/offroad/test-dataset/";
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isBlank() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        String relative = uri.startsWith(prefix) ? uri.substring(prefix.length()) : "";
        if (relative.isBlank()) {
            relative = "manifest.json";
        }
        return resolve(relative);
    }

    private ResponseEntity<Resource> resolve(String relativePath) {
        if (!Files.isDirectory(root)) {
            return ResponseEntity.notFound().build();
        }
        try {
            Path realRoot = root.toRealPath();
            Path candidate = realRoot.resolve(relativePath).normalize();
            if (!candidate.startsWith(realRoot) || !Files.isRegularFile(candidate)) {
                return ResponseEntity.notFound().build();
            }
            Path realFile = candidate.toRealPath();
            if (!realFile.startsWith(realRoot)) {
                return ResponseEntity.notFound().build();
            }
            MediaType mediaType = mediaType(realFile);
            CacheControl cache = relativePath.endsWith("layer_catalog.json")
                    ? CacheControl.noStore()
                    : relativePath.endsWith(".geojson") || relativePath.endsWith(".json")
                    ? CacheControl.maxAge(1, TimeUnit.MINUTES)
                    : CacheControl.maxAge(1, TimeUnit.HOURS);
            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .cacheControl(cache)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(new FileSystemResource(realFile));
        } catch (IOException e) {
            return ResponseEntity.notFound().build();
        }
    }

    private MediaType mediaType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (name.endsWith(".geojson")) {
            return MediaType.parseMediaType("application/geo+json");
        }
        if (name.endsWith(".json")) {
            return MediaType.APPLICATION_JSON;
        }
        if (name.endsWith(".tif") || name.endsWith(".tiff")) {
            return MediaType.parseMediaType("image/tiff");
        }
        return MediaType.APPLICATION_OCTET_STREAM;
    }
}
