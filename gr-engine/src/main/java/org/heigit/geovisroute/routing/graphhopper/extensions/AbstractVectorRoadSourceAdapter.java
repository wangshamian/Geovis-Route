package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.geotools.api.data.SimpleFeatureSource;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.api.feature.type.AttributeDescriptor;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.geometry.jts.JTS;
import org.geotools.referencing.CRS;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.locationtech.jts.geom.Geometry;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared GeoTools processing for Shapefile and GeoPackage adapters.
 */
abstract class AbstractVectorRoadSourceAdapter extends AbstractRoadSourceAdapter {
    protected List<RoadFeature> readFeatureSource(SimpleFeatureSource source,
                                                  CustomRoadNetworkProperties config)
            throws IOException {
        SimpleFeatureType schema = source.getSchema();
        CoordinateReferenceSystem sourceCrs = schema.getCoordinateReferenceSystem();
        String geometryAttribute = config.getGeometryColumn();
        if (geometryAttribute == null || geometryAttribute.isBlank()) {
            geometryAttribute = schema.getGeometryDescriptor().getLocalName();
        }
        List<RoadFeature> features = new java.util.ArrayList<>();
        try (var iterator = source.getFeatures().features()) {
            while (iterator.hasNext()) {
                addVectorFeature(iterator.next(), schema, geometryAttribute,
                        sourceCrs, config, features);
            }
        }
        return features;
    }

    protected void addVectorFeature(SimpleFeature feature,
                                    SimpleFeatureType schema,
                                    String geometryAttribute,
                                    CoordinateReferenceSystem sourceCrs,
                                    CustomRoadNetworkProperties config,
                                    List<RoadFeature> features) throws IOException {
        Object geometryValue = feature.getAttribute(geometryAttribute);
        if (!(geometryValue instanceof Geometry geometry)) {
            return;
        }
        Geometry transformed = transformToWgs84(geometry, sourceCrs);
        Map<String, String> properties = vectorProperties(schema, feature, geometryAttribute);
        RoadFeature road = RoadSourceFeatureSupport.roadFeature(properties, config);
        RoadSourceFeatureSupport.addJtsGeometry(transformed, road);
        if (!road.getLines().isEmpty()) {
            road.setFromCoordinate(RoadSourceFeatureSupport.coordinate(
                    road.getLines().get(0), true));
            road.setToCoordinate(RoadSourceFeatureSupport.coordinate(
                    road.getLines().get(road.getLines().size() - 1), false));
            features.add(road);
        }
    }

    protected String selectTypeName(String[] names, String configuredLayer) {
        if (names.length == 0) {
            throw new IllegalArgumentException("Road source has no vector layers");
        }
        if (configuredLayer == null || configuredLayer.isBlank()) {
            return names[0];
        }
        for (String name : names) {
            if (name.equalsIgnoreCase(configuredLayer)) {
                return name;
            }
        }
        throw new IllegalArgumentException("Layer '" + configuredLayer
                + "' not found. Available layers: " + String.join(", ", names));
    }

    private Map<String, String> vectorProperties(SimpleFeatureType schema,
                                                 SimpleFeature feature,
                                                 String geometryAttribute) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (AttributeDescriptor descriptor : schema.getAttributeDescriptors()) {
            String name = descriptor.getLocalName();
            if (name.equals(geometryAttribute)) {
                continue;
            }
            Object value = feature.getAttribute(name);
            if (value != null) {
                properties.put(name, String.valueOf(value));
            }
        }
        return properties;
    }

    private Geometry transformToWgs84(Geometry geometry,
                                      CoordinateReferenceSystem sourceCrs) throws IOException {
        if (geometry == null || geometry.isEmpty() || sourceCrs == null) {
            return geometry;
        }
        try {
            CoordinateReferenceSystem target = CRS.decode("EPSG:4326", true);
            if (CRS.equalsIgnoreMetadata(sourceCrs, target)) {
                return geometry;
            }
            return JTS.transform(geometry, CRS.findMathTransform(sourceCrs, target, true));
        } catch (Exception e) {
            throw new IOException("Failed to transform road source to EPSG:4326", e);
        }
    }
}
