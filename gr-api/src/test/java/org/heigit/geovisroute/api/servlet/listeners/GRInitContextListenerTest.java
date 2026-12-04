package org.heigit.geovisroute.api.servlet.listeners;

import org.heigit.geovisroute.api.buildsource.BuildDataSourceProperties;
import org.heigit.geovisroute.api.buildsource.BuildSourcePlan;
import org.heigit.geovisroute.api.buildsource.BuildSourceService;
import org.heigit.geovisroute.api.services.GraphService;
import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GRInitContextListenerTest {

    @Test
    void shouldDeferGraphBuildWhenStartupBuildIsDisabled(@TempDir Path tempDir) throws Exception {
        Path configuredSource = tempDir.resolve("configured.osm.pbf");
        Path plannedSource = tempDir.resolve("planned.osm.pbf");
        Files.write(configuredSource, new byte[]{1, 2, 3});
        Files.write(plannedSource, new byte[]{4, 5, 6});

        EngineProperties engineProperties = new EngineProperties();
        engineProperties.setBuildOnStartup(false);
        ProfileProperties profile = new ProfileProperties();
        profile.setEnabled(true);
        profile.getBuild().setSourceFile(configuredSource);
        engineProperties.getProfiles().put("driving-car", profile);

        BuildSourceService buildSourceService = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        buildSourceService.initialize();
        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        BuildDataSourceProperties source = new BuildDataSourceProperties();
        source.setId("planned");
        source.setName("planned.osm.pbf");
        source.setFormat("osm");
        source.setFile(plannedSource.toString());
        plan.setSources(List.of(source));
        buildSourceService.savePlan(plan);

        GraphService graphService = new GraphService(engineProperties, false);
        GRInitContextListener listener =
                new GRInitContextListener(engineProperties, graphService, buildSourceService);

        listener.contextInitialized(null);

        assertThat(engineProperties.getProfiles().get("driving-car")
                .getBuild().getSourceFile()).isEqualTo(configuredSource);
        assertThat(graphService.canStartGraphBuild()).isTrue();
    }
}
