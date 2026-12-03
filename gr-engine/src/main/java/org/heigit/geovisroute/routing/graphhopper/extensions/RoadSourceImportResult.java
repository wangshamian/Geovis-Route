package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.util.ArrayList;
import java.util.List;

/**
 * Uniform result for reading and applying any supported road source.
 */
public record RoadSourceImportResult(
        String sourceId,
        String format,
        String mode,
        int featureCount,
        int segmentCount,
        double lengthMeters,
        int invalidCoordinateCount,
        int nodesAdded,
        int edgesAdded,
        int matchedFeatures,
        int matchedEdges,
        int skippedFeatures,
        int unmatchedFeatures,
        int ambiguousFeatures,
        List<String> warnings) {

    public RoadSourceImportResult {
        warnings = warnings == null ? new ArrayList<>() : new ArrayList<>(warnings);
    }

    public boolean hasGeometry() {
        return featureCount > 0 && segmentCount > 0;
    }
}
