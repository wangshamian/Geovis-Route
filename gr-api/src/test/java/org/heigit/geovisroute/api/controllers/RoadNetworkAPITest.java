package org.heigit.geovisroute.api.controllers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class RoadNetworkAPITest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void shouldCreatePublishAndReadActiveVersion(@TempDir Path tempDir) throws Exception {
        Path geoJson = tempDir.resolve("roads.geojson");
        Files.writeString(geoJson, """
                {
                  "type": "Feature",
                  "properties": {"name": "park road", "highway": "service"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.1, 23.1], [120.2, 23.2]]
                  }
                }
                """);

        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new RoadNetworkAPI(tempDir.resolve("store").toString()))
                .build();
        String requestBody = """
                {
                  "description": "api test",
                  "sources": [
                    {
                      "file": "%s",
                      "mode": "add",
                      "snap_radius": 25
                    }
                  ]
                }
                """.formatted(geoJson.toString().replace("\\", "\\\\"));

        MvcResult created = mockMvc.perform(post("/road-networks/driving-car/versions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andReturn();
        assertThat(created.getResponse().getStatus()).isEqualTo(202);
        JsonNode createdBody = OBJECT_MAPPER.readTree(created.getResponse().getContentAsString());
        assertThat(createdBody.get("status").asText()).isEqualTo("READY");
        assertThat(createdBody.get("requires_graph_rebuild").asBoolean()).isTrue();
        String versionId = createdBody.get("version_id").asText();

        MvcResult published = mockMvc.perform(post(
                        "/road-networks/driving-car/versions/{versionId}/publish", versionId))
                .andReturn();
        assertThat(published.getResponse().getStatus()).isEqualTo(200);
        assertThat(OBJECT_MAPPER.readTree(published.getResponse().getContentAsString())
                .get("status").asText()).isEqualTo("PUBLISHED");

        MvcResult active = mockMvc.perform(get("/road-networks/driving-car/active")).andReturn();
        assertThat(active.getResponse().getStatus()).isEqualTo(200);
        JsonNode activeBody = OBJECT_MAPPER.readTree(active.getResponse().getContentAsString());
        assertThat(activeBody.get("version_id").asText()).isEqualTo(versionId);
        assertThat(activeBody.get("active").asBoolean()).isTrue();

        MvcResult sources = mockMvc.perform(get("/road-networks/driving-car/active/sources"))
                .andReturn();
        assertThat(sources.getResponse().getStatus()).isEqualTo(200);
        assertThat(OBJECT_MAPPER.readTree(sources.getResponse().getContentAsString())
                .get("sources").get(0).get("mode").asText()).isEqualTo("add");
    }

    @Test
    void shouldCreateVersionFromBrowserUpload(@TempDir Path tempDir) throws Exception {
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new RoadNetworkAPI(tempDir.resolve("store").toString()))
                .build();
        String geoJson = """
                {
                  "type": "Feature",
                  "properties": {"name": "uploaded road", "highway": "service"},
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.1, 23.1], [120.2, 23.2]]
                  }
                }
                """;
        String metadata = """
                {
                  "description": "browser upload",
                  "sources": [
                    {
                      "file": "browser-upload.geojson",
                      "mode": "add",
                      "snap_radius": 25
                    }
                  ]
                }
                """;
        MockMultipartFile metadataPart = new MockMultipartFile(
                "metadata", "metadata.json", MediaType.APPLICATION_JSON_VALUE,
                metadata.getBytes(StandardCharsets.UTF_8));
        MockMultipartFile geoJsonPart = new MockMultipartFile(
                "files", "browser-upload.geojson", "application/geo+json",
                geoJson.getBytes(StandardCharsets.UTF_8));

        MvcResult created = mockMvc.perform(multipart(
                        "/road-networks/driving-hgv/versions/upload")
                        .file(metadataPart)
                        .file(geoJsonPart))
                .andReturn();

        assertThat(created.getResponse().getStatus()).isEqualTo(202);
        JsonNode body = OBJECT_MAPPER.readTree(created.getResponse().getContentAsString());
        assertThat(body.get("status").asText()).isEqualTo("READY");
        assertThat(body.get("sources").get(0).get("stored_file").asText())
                .isEqualTo("sources/001.geojson");
        assertThat(body.get("sources").get(0).get("feature_count").asInt()).isEqualTo(1);

        String versionId = body.get("version_id").asText();
        MvcResult source = mockMvc.perform(get(
                        "/road-networks/driving-hgv/versions/{versionId}/sources/{sourceId}",
                        versionId, "source-1"))
                .andReturn();
        assertThat(source.getResponse().getStatus()).isEqualTo(200);
        assertThat(OBJECT_MAPPER.readTree(source.getResponse().getContentAsString())
                .get("type").asText()).isEqualTo("Feature");
    }
}
