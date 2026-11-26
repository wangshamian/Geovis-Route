package com.graphhopper.gtfs;

import com.graphhopper.GraphHopperConfig;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class GraphHopperGtfsTest {

    @Test
    void shouldCloseWhenNoGtfsStorageWasCreated() {
        GraphHopperGtfs graphHopper = new GraphHopperGtfs(new GraphHopperConfig());

        assertThat(graphHopper.getGtfsStorage()).isNull();
        assertThatCode(graphHopper::close).doesNotThrowAnyException();
    }
}
