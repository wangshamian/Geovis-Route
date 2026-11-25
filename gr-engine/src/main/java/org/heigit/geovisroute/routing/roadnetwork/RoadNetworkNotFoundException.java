package org.heigit.geovisroute.routing.roadnetwork;

/**
 * Raised when a requested network or version does not exist.
 */
public class RoadNetworkNotFoundException extends RuntimeException {
    public RoadNetworkNotFoundException(String message) {
        super(message);
    }
}
