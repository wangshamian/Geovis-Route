package org.heigit.geovisroute.routing.roadnetwork;

import lombok.Getter;
import lombok.Setter;
import org.heigit.geovisroute.config.profile.CustomRoadSourceProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Request for creating a road network version from server-side GeoJSON sources.
 */
@Getter
@Setter
public class RoadNetworkVersionRequest {
    private String description;
    private List<CustomRoadSourceProperties> sources = new ArrayList<>();
}
