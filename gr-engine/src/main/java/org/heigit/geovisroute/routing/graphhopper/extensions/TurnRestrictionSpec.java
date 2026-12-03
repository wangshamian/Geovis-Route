package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.util.LinkedHashMap;
import java.util.Map;

public record TurnRestrictionSpec(String fromNodeId, String viaNodeId, String toNodeId,
                                  Map<String, String> tags) {
    public TurnRestrictionSpec {
        tags = tags == null ? Map.of() : new LinkedHashMap<>(tags);
    }
}
