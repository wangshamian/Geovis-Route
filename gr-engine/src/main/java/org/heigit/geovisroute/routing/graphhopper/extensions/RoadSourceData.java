package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified in-memory representation produced by every supported source format.
 */
public final class RoadSourceData {
    private final String sourceId;
    private final String format;
    private final List<RoadFeature> features;
    private final List<TurnRestrictionSpec> turnRestrictions;
    private final List<String> warnings;
    private final RoadSourceStats stats;

    public RoadSourceData(String sourceId,
                          String format,
                          List<RoadFeature> features,
                          List<TurnRestrictionSpec> turnRestrictions,
                          List<String> warnings) {
        this.sourceId = sourceId;
        this.format = format;
        this.features = features == null ? new ArrayList<>() : new ArrayList<>(features);
        this.turnRestrictions = turnRestrictions == null
                ? new ArrayList<>() : new ArrayList<>(turnRestrictions);
        this.warnings = warnings == null ? new ArrayList<>() : new ArrayList<>(warnings);
        this.stats = RoadSourceStats.from(this.features);
    }

    public String sourceId() {
        return sourceId;
    }

    public String format() {
        return format;
    }

    public List<RoadFeature> features() {
        return features;
    }

    public List<TurnRestrictionSpec> turnRestrictions() {
        return turnRestrictions;
    }

    public List<String> warnings() {
        return warnings;
    }

    public RoadSourceStats stats() {
        return stats;
    }
}
