package org.heigit.geovisroute.api.controllers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.heigit.geovisroute.api.buildsource.BuildSourceService;
import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

class BuildSourceAPITest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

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
        assertThat(previewBody.get("sources")).hasSize(1);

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
