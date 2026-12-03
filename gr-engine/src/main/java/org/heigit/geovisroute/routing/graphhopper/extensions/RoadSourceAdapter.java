package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Symmetric contract implemented by every supported road-source format.
 */
public interface RoadSourceAdapter {
    String format();

    RoadSourceData read(Path file, CustomRoadNetworkProperties config) throws IOException;
}
