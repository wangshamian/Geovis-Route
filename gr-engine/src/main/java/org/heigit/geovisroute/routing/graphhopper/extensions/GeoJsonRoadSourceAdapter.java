package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * GeoJSON format adapter.
 */
final class GeoJsonRoadSourceAdapter extends AbstractRoadSourceAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeoJsonRoadSourceAdapter.class);

    @Override
    public String format() {
        return RoadSourceFormat.GEOJSON;
    }

    @Override
    public RoadSourceData read(Path file, CustomRoadNetworkProperties config) throws IOException {
        requireFile(file);
        return result(file, readGeoJson(Files.readString(file,
                RoadSourceFeatureSupport.charset(config)), config));
    }

    List<RoadFeature> readGeoJson(String geoJson) {
        return readGeoJson(geoJson, new CustomRoadNetworkProperties());
    }

    List<RoadFeature> readGeoJson(String geoJson, CustomRoadNetworkProperties config) {
        JSONObject root = new JSONObject(geoJson);
        List<RoadFeature> features = new ArrayList<>();
        String type = root.optString("type");
        if ("FeatureCollection".equals(type)) {
            JSONArray array = root.optJSONArray("features");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    addFeature(array.optJSONObject(i), features, config);
                }
            }
        } else if ("Feature".equals(type)) {
            addFeature(root, features, config);
        } else {
            RoadFeature road = RoadSourceFeatureSupport.roadFeature(
                    Collections.emptyMap(), config);
            addGeometry(root, Collections.emptyMap(), List.of(road), config);
            if (!road.getLines().isEmpty()) {
                features.add(road);
            }
        }
        return features;
    }

    private void addFeature(JSONObject feature, List<RoadFeature> features,
                            CustomRoadNetworkProperties config) {
        if (feature == null) {
            return;
        }
        JSONObject geometry = feature.optJSONObject("geometry");
        if (geometry == null) {
            return;
        }
        Map<String, String> properties =
                RoadSourceFeatureSupport.properties(feature.optJSONObject("properties"));
        RoadFeature road = RoadSourceFeatureSupport.roadFeature(properties, config);
        addGeometry(geometry, properties, List.of(road), config);
        if (!road.getLines().isEmpty()) {
            features.add(road);
        }
    }

    private void addGeometry(JSONObject geometry, Map<String, String> properties,
                             List<RoadFeature> target, CustomRoadNetworkProperties config) {
        String type = geometry.optString("type");
        if ("LineString".equals(type)) {
            List<double[]> line = readLine(geometry.optJSONArray("coordinates"));
            if (line.size() > 1) {
                RoadFeature road = target.isEmpty()
                        ? RoadSourceFeatureSupport.roadFeature(properties, config)
                        : target.get(0);
                road.getLines().add(line);
                road.setFromCoordinate(line.get(0));
                road.setToCoordinate(line.get(line.size() - 1));
            }
        } else if ("MultiLineString".equals(type)) {
            JSONArray lines = geometry.optJSONArray("coordinates");
            if (lines != null) {
                RoadFeature road = target.isEmpty()
                        ? RoadSourceFeatureSupport.roadFeature(properties, config)
                        : target.get(0);
                for (int i = 0; i < lines.length(); i++) {
                    List<double[]> line = readLine(lines.optJSONArray(i));
                    if (line.size() > 1) {
                        road.getLines().add(line);
                    }
                }
                if (!road.getLines().isEmpty()) {
                    road.setFromCoordinate(RoadSourceFeatureSupport.coordinate(
                            road.getLines().get(0), true));
                    road.setToCoordinate(RoadSourceFeatureSupport.coordinate(
                            road.getLines().get(road.getLines().size() - 1), false));
                }
            }
        } else if ("GeometryCollection".equals(type)) {
            JSONArray geometries = geometry.optJSONArray("geometries");
            if (geometries != null) {
                for (int i = 0; i < geometries.length(); i++) {
                    addGeometry(geometries.optJSONObject(i), properties, target, config);
                }
            }
        } else {
            LOGGER.warn("Unsupported GeoJSON geometry type: {}", type);
        }
    }

    private List<double[]> readLine(JSONArray coordinates) {
        List<double[]> line = new ArrayList<>();
        if (coordinates == null) {
            return line;
        }
        for (int i = 0; i < coordinates.length(); i++) {
            JSONArray position = coordinates.optJSONArray(i);
            if (position == null || position.length() < 2) {
                continue;
            }
            RoadSourceFeatureSupport.addCoordinate(
                    line, new double[]{position.getDouble(1), position.getDouble(0)});
        }
        return line;
    }
}
