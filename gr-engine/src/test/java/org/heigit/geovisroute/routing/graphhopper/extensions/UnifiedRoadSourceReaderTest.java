package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class UnifiedRoadSourceReaderTest {

    @Test
    void shouldConvertOsmToUnifiedRoadSourceData(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("roads.osm");
        Files.writeString(osm, """
                <?xml version="1.0" encoding="UTF-8"?>
                <osm version="0.6">
                  <node id="1" lat="23.10" lon="120.10"/>
                  <node id="2" lat="23.15" lon="120.15"/>
                  <node id="3" lat="23.20" lon="120.20"/>
                  <way id="10">
                    <nd ref="1"/>
                    <nd ref="2"/>
                    <nd ref="3"/>
                    <tag k="highway" v="primary"/>
                    <tag k="maxheight" v="3.5"/>
                  </way>
                  <relation id="20">
                    <member type="node" ref="1" role="from"/>
                    <member type="node" ref="2" role="via"/>
                    <member type="node" ref="3" role="to"/>
                    <tag k="type" v="restriction"/>
                    <tag k="restriction" v="no_right_turn"/>
                  </relation>
                </osm>
                """);

        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setFile(osm.toString());

        RoadSourceData data = new UnifiedRoadSourceReader().read(config);

        assertThat(data.format()).isEqualTo("osm");
        assertThat(data.features()).hasSize(2);
        assertThat(data.features().get(0).getTags())
                .containsEntry("highway", "primary")
                .containsEntry("maxheight", "3.5")
                .containsEntry("road_id", "10");
        assertThat(data.features().get(0).getFromNodeId()).isEqualTo("1");
        assertThat(data.features().get(0).getToNodeId()).isEqualTo("2");
        assertThat(data.turnRestrictions()).hasSize(1);
        assertThat(data.stats().featureCount()).isEqualTo(2);
        assertThat(data.stats().segmentCount()).isEqualTo(2);
    }
}
