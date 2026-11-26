package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.util.LinkedHashMap;
import java.util.Map;

record TurnRestrictionSpec(String fromNodeId, String viaNodeId, String toNodeId,
                           Map<String, String> tags) {
    TurnRestrictionSpec {
        tags = tags == null ? Map.of() : new LinkedHashMap<>(tags);
    }
}
