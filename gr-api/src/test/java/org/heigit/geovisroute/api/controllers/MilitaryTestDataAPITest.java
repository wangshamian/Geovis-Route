package org.heigit.geovisroute.api.controllers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class MilitaryTestDataAPITest {

    @Test
    void shouldServeLayerCatalogPreviewAndGeoJson() throws Exception {
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new MilitaryTestDataAPI("data/military-offroad"))
                .build();

        var catalog = mockMvc.perform(get("/offroad/test-dataset/preview/layer_catalog.json"))
                .andReturn();
        var preview = mockMvc.perform(get("/offroad/test-dataset/preview/slope.png"))
                .andReturn();
        var osm = mockMvc.perform(get(
                        "/offroad/test-dataset/osm/military-road-restrictions.geojson"))
                .andReturn();
        var manifest = mockMvc.perform(get("/offroad/test-dataset/manifest"))
                .andReturn();
        var contextCatalog = mockMvc.perform(get(
                        "/gr/offroad/test-dataset/preview/layer_catalog.json")
                        .contextPath("/gr"))
                .andReturn();

        assertThat(catalog.getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.getResponse().getContentType()).contains("application/json");
        assertThat(catalog.getResponse().getHeader("Cache-Control")).contains("no-store");
        var catalogJson = new ObjectMapper().readTree(catalog.getResponse().getContentAsString());
        assertThat(catalogJson.path("bbox").get(0).asDouble()).isLessThanOrEqualTo(118.15);
        assertThat(catalogJson.path("bbox").get(2).asDouble()).isGreaterThanOrEqualTo(122.1);
        assertThat(catalogJson.path("layers").toString())
                .contains("dynamic-taiwan-water-depth-normal")
                .contains("open-gebco-depth")
                .doesNotContain("dynamic-water-depth-normal")
                .doesNotContain("taipei-military-test")
                .doesNotContain("terrain-elevation")
                .doesNotContain("开源派生地形")
                .doesNotContain("open-worldcover")
                .doesNotContain("osm-restrictions");
        JsonNode gebco = null;
        for (JsonNode layer : catalogJson.path("layers")) {
            if ("open-gebco-depth".equals(layer.path("id").asText())) {
                gebco = layer;
                break;
            }
        }
        assertThat(gebco).isNotNull();
        assertThat(gebco.path("bbox").get(0).asDouble()).isEqualTo(118.15);
        assertThat(gebco.path("bbox").get(1).asDouble()).isEqualTo(21.8);
        assertThat(gebco.path("bbox").get(2).asDouble()).isEqualTo(122.1);
        assertThat(gebco.path("bbox").get(3).asDouble()).isEqualTo(26.4);
        assertThat(preview.getResponse().getStatus()).isEqualTo(200);
        assertThat(preview.getResponse().getContentType()).contains("image/png");
        assertThat(osm.getResponse().getStatus()).isEqualTo(200);
        assertThat(osm.getResponse().getContentType()).contains("application/geo+json");
        assertThat(manifest.getResponse().getStatus()).isEqualTo(200);
        assertThat(contextCatalog.getResponse().getStatus()).isEqualTo(200);
        assertThat(contextCatalog.getResponse().getContentAsString()).contains("\"layers\"");
    }

    @Test
    void shouldRejectPathTraversal() throws Exception {
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new MilitaryTestDataAPI("data/military-offroad"))
                .build();

        var response = mockMvc.perform(get(
                        "/offroad/test-dataset/%2e%2e/%2e%2e/pom.xml"))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isBetween(400, 499);
    }
}
