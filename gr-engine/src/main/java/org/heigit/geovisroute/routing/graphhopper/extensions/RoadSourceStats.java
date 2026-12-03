package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.graphhopper.util.DistanceCalcEarth;

import java.util.List;

/**
 * Common statistics used by preview, validation and build reporting.
 */
public record RoadSourceStats(int featureCount,
                              int segmentCount,
                              double lengthMeters,
                              int invalidCoordinateCount) {

    public static RoadSourceStats from(List<RoadFeature> features) {
        int segments = 0;
        int invalidCoordinates = 0;
        double lengthMeters = 0d;
        for (RoadFeature feature : features) {
            for (List<double[]> line : feature.getLines()) {
                for (int i = 0; i < line.size(); i++) {
                    double[] point = line.get(i);
                    if (!isValidCoordinate(point)) {
                        invalidCoordinates++;
                    }
                    if (i > 0) {
                        double[] previous = line.get(i - 1);
                        lengthMeters += DistanceCalcEarth.DIST_EARTH.calcDist(
                                previous[0], previous[1], point[0], point[1]);
                        segments++;
                    }
                }
            }
        }
        return new RoadSourceStats(features.size(), segments, lengthMeters, invalidCoordinates);
    }

    private static boolean isValidCoordinate(double[] point) {
        return point != null
                && point.length >= 2
                && Double.isFinite(point[0])
                && Double.isFinite(point[1])
                && point[0] >= -90
                && point[0] <= 90
                && point[1] >= -180
                && point[1] <= 180;
    }
}
