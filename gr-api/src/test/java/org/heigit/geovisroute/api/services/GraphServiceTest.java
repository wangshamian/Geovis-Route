package org.heigit.geovisroute.api.services;

import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.routing.RoutingProfileManagerStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GraphServiceTest {

    @BeforeEach
    @AfterEach
    void resetManagerStatus() {
        RoutingProfileManagerStatus.setReady(false);
        RoutingProfileManagerStatus.setFailed(false);
        RoutingProfileManagerStatus.setShutdown(false);
    }

    @Test
    void shouldAllowDeferredBuildAfterManualStartupIsIdle() {
        EngineProperties engineProperties = new EngineProperties();
        engineProperties.setBuildOnStartup(false);
        GraphService graphService = new GraphService(engineProperties, false);
        graphService.setIsActivatingGraphs(false);

        assertThat(graphService.canStartGraphBuild()).isTrue();

        graphService.setIsActivatingGraphs(true);
        assertThat(graphService.canStartGraphBuild()).isFalse();
    }

    @Test
    void shouldNotAllowBuildBeforeStartupInitializationWhenEnabled() {
        EngineProperties engineProperties = new EngineProperties();
        GraphService graphService = new GraphService(engineProperties, false);
        graphService.setIsActivatingGraphs(false);

        assertThat(engineProperties.getBuildOnStartup()).isTrue();
        assertThat(graphService.canStartGraphBuild()).isFalse();
    }
}
