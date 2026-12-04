package com.graphhopper;

import com.graphhopper.routing.TestProfiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class MultipleOsmImportTest {

    @Test
    void shouldAppendAdditionalOsmToExistingGraph(@TempDir Path tempDir) throws IOException {
        Path first = writeOsm(tempDir.resolve("first.osm"), 1, 23.10, 120.10);
        Path second = writeOsm(tempDir.resolve("second.osm"), 11, 24.10, 121.10);

        GraphHopper graphHopper = new AdditionalOsmGraphHopper(second)
                .setOSMFile(first.toString())
                .setGraphHopperLocation(tempDir.resolve("graph").toString())
                .setStoreOnFlush(false)
                .setProfiles(TestProfiles.accessAndSpeed("car"))
                .setEncodedValuesString("car_access,car_average_speed")
                .importOrLoad();
        try {
            assertThat(graphHopper.getBaseGraph().getNodes()).isEqualTo(4);
            assertThat(graphHopper.getBaseGraph().getEdges()).isEqualTo(2);
        } finally {
            graphHopper.close();
        }
    }

    private Path writeOsm(Path file, long firstNodeId, double lat, double lon) throws IOException {
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <osm version="0.6" generator="test">
                  <node id="%d" lat="%s" lon="%s"/>
                  <node id="%d" lat="%s" lon="%s"/>
                  <way id="%d">
                    <nd ref="%d"/>
                    <nd ref="%d"/>
                    <tag k="highway" v="primary"/>
                  </way>
                </osm>
                """.formatted(
                firstNodeId, lat, lon,
                firstNodeId + 1, lat + 0.01, lon + 0.01,
                firstNodeId + 100,
                firstNodeId, firstNodeId + 1));
        return file;
    }

    private static final class AdditionalOsmGraphHopper extends GraphHopper {
        private final Path additionalOsm;

        private AdditionalOsmGraphHopper(Path additionalOsm) {
            this.additionalOsm = additionalOsm;
        }

        @Override
        protected void importOSM() {
            super.importOSM();
            importAdditionalOSM(additionalOsm.toFile());
        }
    }
}
