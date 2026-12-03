package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Format-independent road feature produced by every road-source adapter.
 */
public final class RoadFeature {
    private final Map<String, String> tags;
    private final List<List<double[]>> lines = new ArrayList<>();
    private String fromNodeId;
    private String toNodeId;
    private double[] fromCoordinate;
    private double[] toCoordinate;

    public RoadFeature(Map<String, String> tags) {
        this.tags = tags == null ? new LinkedHashMap<>() : new LinkedHashMap<>(tags);
    }

    public Map<String, String> getTags() {
        return tags;
    }

    public List<List<double[]>> getLines() {
        return lines;
    }

    public String getFromNodeId() {
        return fromNodeId;
    }

    public void setFromNodeId(String fromNodeId) {
        this.fromNodeId = fromNodeId;
    }

    public String getToNodeId() {
        return toNodeId;
    }

    public void setToNodeId(String toNodeId) {
        this.toNodeId = toNodeId;
    }

    public double[] getFromCoordinate() {
        return fromCoordinate;
    }

    public void setFromCoordinate(double[] fromCoordinate) {
        this.fromCoordinate = fromCoordinate == null ? null : fromCoordinate.clone();
    }

    public double[] getToCoordinate() {
        return toCoordinate;
    }

    public void setToCoordinate(double[] toCoordinate) {
        this.toCoordinate = toCoordinate == null ? null : toCoordinate.clone();
    }
}
