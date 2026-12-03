package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.geotools.api.data.SimpleFeatureReader;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.api.filter.Filter;
import org.geotools.geopkg.FeatureEntry;
import org.geotools.geopkg.GeoPackage;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * GeoPackage format adapter.
 */
final class GeoPackageRoadSourceAdapter extends AbstractVectorRoadSourceAdapter {
    @Override
    public String format() {
        return RoadSourceFormat.GEOPACKAGE;
    }

    @Override
    public RoadSourceData read(Path file, CustomRoadNetworkProperties config) throws IOException {
        requireFile(file);
        try (GeoPackage geopackage = new GeoPackage(file.toFile())) {
            geopackage.init();
            FeatureEntry entry = selectEntry(geopackage, config.getLayer());
            List<RoadFeature> features = new ArrayList<>();
            try (SimpleFeatureReader reader = geopackage.reader(entry, Filter.INCLUDE, null)) {
                SimpleFeatureType schema = reader.getFeatureType();
                String geometryAttribute = config.getGeometryColumn();
                if (geometryAttribute == null || geometryAttribute.isBlank()) {
                    geometryAttribute = entry.getGeometryColumn();
                }
                while (reader.hasNext()) {
                    addVectorFeature(reader.next(), schema, geometryAttribute,
                            schema.getCoordinateReferenceSystem(), config, features);
                }
            }
            return result(file, features);
        }
    }

    private FeatureEntry selectEntry(GeoPackage geopackage, String configuredLayer)
            throws IOException {
        List<FeatureEntry> features = geopackage.features();
        if (features.isEmpty()) {
            throw new IOException("GeoPackage has no feature layers");
        }
        if (configuredLayer == null || configuredLayer.isBlank()) {
            return features.get(0);
        }
        for (FeatureEntry entry : features) {
            if (entry.getTableName().equalsIgnoreCase(configuredLayer)) {
                return entry;
            }
        }
        throw new IllegalArgumentException("Layer '" + configuredLayer
                + "' not found. Available layers: "
                + features.stream().map(FeatureEntry::getTableName).toList());
    }
}
