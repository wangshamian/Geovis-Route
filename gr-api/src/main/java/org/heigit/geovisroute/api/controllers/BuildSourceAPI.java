package org.heigit.geovisroute.api.controllers;

import org.heigit.geovisroute.api.buildsource.BuildSourcePlan;
import org.heigit.geovisroute.api.buildsource.BuildSourceGeometryPreviewRequest;
import org.heigit.geovisroute.api.buildsource.BuildSourceService;
import org.heigit.geovisroute.api.buildsource.BuildSourceStatus;
import org.heigit.geovisroute.api.buildsource.BuildSourceValidation;
import org.heigit.geovisroute.routing.RoutingProfileManagerStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/build-sources")
public class BuildSourceAPI {
    private final BuildSourceService buildSourceService;

    public BuildSourceAPI(BuildSourceService buildSourceService) {
        this.buildSourceService = buildSourceService;
    }

    @GetMapping(produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> getPlan() {
        return ResponseEntity.ok(stateResponse());
    }

    @PutMapping(consumes = "application/json", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> savePlan(@RequestBody BuildSourcePlan plan) {
        try {
            BuildSourcePlan saved = buildSourceService.savePlan(plan);
            return ResponseEntity.ok(Map.of(
                    "plan", saved,
                    "profiles", buildSourceService.getAvailableProfiles(),
                    "validation", buildSourceService.validate(saved)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return error(409, e.getMessage());
        }
    }

    @PostMapping(value = "/validate", consumes = "application/json",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> validate(@RequestBody BuildSourcePlan plan) {
        BuildSourceValidation validation = buildSourceService.validate(plan);
        return ResponseEntity.ok(validation);
    }

    @PostMapping(value = "/preview", consumes = "application/json",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> preview(@RequestBody BuildSourcePlan plan) {
        return ResponseEntity.ok(buildSourceService.preview(plan));
    }

    @PostMapping(value = "/geometry-preview", consumes = "application/json",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> previewGeometry(@RequestBody BuildSourceGeometryPreviewRequest request) {
        try {
            return ResponseEntity.ok(buildSourceService.previewGeometry(request.getSources()));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        }
    }

    @PostMapping(value = "/build", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> build() {
        try {
            BuildSourceStatus status = buildSourceService.startBuild();
            return ResponseEntity.accepted().body(Map.of(
                    "status", status,
                    "plan", buildSourceService.getPlan()));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return error(409, e.getMessage());
        }
    }

    @GetMapping(value = "/managed", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> getManagedSources() {
        return ResponseEntity.ok(Map.of("sources", buildSourceService.getManagedSources()));
    }

    @DeleteMapping(value = "/managed/{id}", produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> deleteManagedSource(@PathVariable String id) {
        if (!buildSourceService.deleteManagedSource(id)) {
            return error(404, "数据源管理记录不存在");
        }
        return ResponseEntity.ok(Map.of("sources", buildSourceService.getManagedSources()));
    }

    @PostMapping(value = "/upload", consumes = "multipart/form-data",
            produces = "application/json;charset=UTF-8")
    public ResponseEntity<?> upload(
            @RequestParam(value = "role", defaultValue = "data") String role,
            @RequestPart("files") List<MultipartFile> files) {
        try {
            return ResponseEntity.ok(buildSourceService.storeUpload(role, files));
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return error(500, e.getMessage());
        }
    }

    private Map<String, Object> stateResponse() {
        BuildSourcePlan plan = buildSourceService.getPlan();
        BuildSourceStatus status = stateStatus(plan.getStatus(), buildSourceService.isBuilding());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("plan", plan);
        body.put("profiles", buildSourceService.getAvailableProfiles());
        body.put("validation", buildSourceService.validate(plan));
        body.put("status", status);
        body.put("buildOnStartup", buildSourceService.isBuildOnStartupEnabled());
        body.put("engineReady", RoutingProfileManagerStatus.isReady());
        body.put("managedSources", buildSourceService.getManagedSources());
        return body;
    }

    BuildSourceStatus stateStatus(BuildSourceStatus planStatus, boolean buildActive) {
        BuildSourceStatus status = planStatus == null ? new BuildSourceStatus() : planStatus.copy();
        boolean startupBuildDisabled = !buildSourceService.isBuildOnStartupEnabled();
        boolean deferredStatus = "READY".equals(status.getState())
                || ("BUILDING".equals(status.getState()) && !buildActive);
        if (startupBuildDisabled && !RoutingProfileManagerStatus.isReady() && deferredStatus) {
            status.setState("IDLE");
            status.setMessage("服务已启动，等待在页面点击“开始建图”");
            status.setStartedAt(null);
            status.setFinishedAt(null);
        }
        return status;
    }

    private ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message == null ? "操作失败" : message);
        return ResponseEntity.status(status).body(body);
    }
}
