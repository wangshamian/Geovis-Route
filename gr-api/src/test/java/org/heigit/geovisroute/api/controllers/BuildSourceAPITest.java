package org.heigit.geovisroute.api.controllers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.heigit.geovisroute.api.buildsource.BuildSourcePlan;
import org.heigit.geovisroute.api.buildsource.BuildSourceService;
import org.heigit.geovisroute.api.buildsource.BuildSourceStatus;
import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.heigit.geovisroute.routing.RoutingProfileManagerStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

class BuildSourceAPITest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void shouldReportDeferredStartupInsteadOfPersistedReadyStatus(@TempDir Path tempDir) throws Exception {
        Path source = tempDir.resolve("region.osm.pbf");
        Files.write(source, new byte[]{1, 2, 3});
        Path store = tempDir.resolve("build-sources");
        Files.createDirectories(store);
        Files.writeString(store.resolve("plan.json"), """
                {
                  "profiles": ["driving-car"],
                  "sources": [{
                    "id": "osm",
                    "name": "region.osm.pbf",
                    "format": "osm",
                    "file": "%s",
                    "mode": "add",
                    "enabled": true
                  }],
                  "status": {
                    "state": "READY",
                    "message": "建图完成"
                  }
                }
                """.formatted(source.toString().replace("\\", "\\\\")));

        EngineProperties engineProperties = new EngineProperties();
        engineProperties.setBuildOnStartup(false);
        engineProperties.getProfileDefault().setEnabled(false);
        ProfileProperties profile = new ProfileProperties();
        profile.setEnabled(true);
        engineProperties.getProfiles().put("driving-car", profile);

        BuildSourceService service = new BuildSourceService(
                engineProperties, null, store.toString());
        service.initialize();
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new BuildSourceAPI(service))
                .build();

        MvcResult initial = mockMvc.perform(get("/build-sources")).andReturn();
        JsonNode body = MAPPER.readTree(initial.getResponse().getContentAsString());

        assertThat(body.get("buildOnStartup").asBoolean()).isFalse();
        assertThat(body.get("engineReady").asBoolean()).isFalse();
        assertThat(body.get("status").get("state").asText()).isEqualTo("IDLE");
        assertThat(body.get("status").get("message").asText()).contains("页面点击");
    }

    @Test
    void shouldExposeActiveBuildBeforeEngineIsReady(@TempDir Path tempDir) {
        BuildSourceStatus building = new BuildSourceStatus();
        building.setState("BUILDING");
        building.setMessage("正在重建路由图");
        building.setStartedAt("2026-12-04T06:56:37Z");
        EngineProperties engineProperties = new EngineProperties();
        engineProperties.setBuildOnStartup(false);
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();
        BuildSourceAPI api = new BuildSourceAPI(service);

        RoutingProfileManagerStatus.setReady(false);
        try {
            BuildSourceStatus active = api.stateStatus(building, true);
            BuildSourceStatus stale = api.stateStatus(building, false);

            assertThat(active.getState()).isEqualTo("BUILDING");
            assertThat(active.getMessage()).isEqualTo("正在重建路由图");
            assertThat(active.getStartedAt()).isEqualTo("2026-12-04T06:56:37Z");
            assertThat(stale.getState()).isEqualTo("IDLE");
        } finally {
            RoutingProfileManagerStatus.setReady(false);
            RoutingProfileManagerStatus.setFailed(false);
            RoutingProfileManagerStatus.setShutdown(false);
        }
    }

    @Test
    void shouldManageBuildSourcePlan(@TempDir Path tempDir) throws Exception {
        Path geoJson = tempDir.resolve("roads.geojson");
        Files.writeString(geoJson, """
                {"type":"Feature","properties":{"maxheight":"3.5"},
                 "geometry":{"type":"LineString","coordinates":[[120.1,23.1],[120.2,23.2]]}}
                """);

        EngineProperties engineProperties = new EngineProperties();
        engineProperties.getProfileDefault().setEnabled(false);
        ProfileProperties profile = new ProfileProperties();
        profile.setEnabled(true);
        engineProperties.getProfiles().put("driving-car", profile);

        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new BuildSourceAPI(service))
                .build();

        MvcResult initial = mockMvc.perform(get("/build-sources")).andReturn();
        assertThat(initial.getResponse().getStatus()).isEqualTo(200);
        JsonNode initialBody = MAPPER.readTree(initial.getResponse().getContentAsString());
        assertThat(initialBody.get("profiles").get(0).asText()).isEqualTo("driving-car");
        assertThat(initialBody.get("managedSources")).isEmpty();
        assertThat(initialBody.get("buildOnStartup").asBoolean()).isTrue();

        MvcResult managed = mockMvc.perform(get("/build-sources/managed")).andReturn();
        assertThat(managed.getResponse().getStatus()).isEqualTo(200);
        assertThat(MAPPER.readTree(managed.getResponse().getContentAsString())
                .get("sources")).isEmpty();

        MvcResult missing = mockMvc.perform(delete("/build-sources/managed/missing")).andReturn();
        assertThat(missing.getResponse().getStatus()).isEqualTo(404);

        String plan = """
                {
                  "profiles": ["driving-car"],
                  "sources": [
                    {
                      "id": "gpkg",
                      "name": "roads.geojson",
                      "format": "geojson",
                      "file": "%s",
                      "enabled": true,
                      "mode": "overlay",
                      "match_strategy": "stable_id_then_geometry",
                      "stable_id_column": "road_id",
                      "min_match_coverage": 0.8,
                      "on_unmatched": "warn",
                      "on_ambiguous": "all",
                      "missing_value_policy": "keep",
                      "overlay_tags": ["maxheight", "maxweight"]
                    }
                  ]
                }
                """.formatted(geoJson.toString().replace("\\", "\\\\"));

        MvcResult saved = mockMvc.perform(put("/build-sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(plan))
                .andReturn();
        assertThat(saved.getResponse().getStatus()).isEqualTo(200);
        assertThat(MAPPER.readTree(saved.getResponse().getContentAsString())
                .get("validation").get("valid").asBoolean()).isTrue();
        JsonNode savedPlan = MAPPER.readTree(saved.getResponse().getContentAsString()).get("plan");
        assertThat(savedPlan.get("sources").get(0).get("match_strategy").asText())
                .isEqualTo("stable_id_then_geometry");
        assertThat(savedPlan.get("sources").get(0).get("overlay_tags").get(0).asText())
                .isEqualTo("maxheight");
        assertThat(savedPlan.get("source_version_id").asText()).startsWith("bsv-");

        MvcResult validated = mockMvc.perform(post("/build-sources/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(plan))
                .andReturn();
        assertThat(validated.getResponse().getStatus()).isEqualTo(200);
        assertThat(MAPPER.readTree(validated.getResponse().getContentAsString())
                .get("valid").asBoolean()).isTrue();

        MvcResult preview = mockMvc.perform(post("/build-sources/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(plan))
                .andReturn();
        assertThat(preview.getResponse().getStatus()).isEqualTo(200);
        JsonNode previewBody = MAPPER.readTree(preview.getResponse().getContentAsString());
        assertThat(previewBody.get("validation").get("valid").asBoolean()).isTrue();
        assertThat(previewBody.get("sourceVersionId").asText()).startsWith("bsv-");
        assertThat(previewBody.get("sources")).hasSize(1);

        String geometryRequest = """
                {
                  "sources": [
                    {
                      "id": "roads",
                      "name": "roads.geojson",
                      "format": "geojson",
                      "file": "%s",
                      "mode": "add",
                      "enabled": true
                    }
                  ]
                }
                """.formatted(geoJson.toString().replace("\\", "\\\\"));
        MvcResult geometry = mockMvc.perform(post("/build-sources/geometry-preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(geometryRequest))
                .andReturn();
        assertThat(geometry.getResponse().getStatus()).isEqualTo(200);
        JsonNode geometryBody = MAPPER.readTree(geometry.getResponse().getContentAsString());
        assertThat(geometryBody.get("lineCount").asInt()).isEqualTo(1);
        JsonNode geoJsonPreview = geometryBody.get("sources").get(0).get("geoJson");
        assertThat(geoJsonPreview.get("type").asText()).isEqualTo("FeatureCollection");
        JsonNode coordinates = geoJsonPreview.get("features").get(0)
                .get("geometry").get("coordinates");
        assertThat(coordinates).hasSize(2);
        assertThat(coordinates.get(0).get(0).asDouble()).isEqualTo(120.1);
        assertThat(coordinates.get(0).get(1).asDouble()).isEqualTo(23.1);

        MockMultipartFile upload = new MockMultipartFile(
                "files", "roads.gpkg", "application/octet-stream", new byte[]{4, 5, 6});
        MvcResult uploaded = mockMvc.perform(multipart("/build-sources/upload")
                        .file(upload)
                        .param("role", "data"))
                .andReturn();
        assertThat(uploaded.getResponse().getStatus()).isEqualTo(200);
        assertThat(MAPPER.readTree(uploaded.getResponse().getContentAsString())
                .get("format").asText()).isEqualTo("geopackage");
    }
}
