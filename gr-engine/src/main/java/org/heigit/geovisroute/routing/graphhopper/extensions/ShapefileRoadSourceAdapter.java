package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.geotools.api.data.DataStore;
import org.geotools.api.data.FileDataStoreFinder;
import org.geotools.api.data.SimpleFeatureSource;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Shapefile format adapter.
 */
final class ShapefileRoadSourceAdapter extends AbstractVectorRoadSourceAdapter {
    @Override
    public String format() {
        return RoadSourceFormat.SHAPEFILE;
    }

    @Override
    public RoadSourceData read(Path file, CustomRoadNetworkProperties config) throws IOException {
        requireFile(file);
        DataStore store = FileDataStoreFinder.getDataStore(file.toFile());
        if (store == null) {
            throw new IOException("No GeoTools data store found for " + file.toAbsolutePath());
        }
        try {
            String typeName = selectTypeName(store.getTypeNames(), config.getLayer());
            SimpleFeatureSource source = store.getFeatureSource(typeName);
            return result(file, readFeatureSource(source, config));
        } finally {
            store.dispose();
        }
    }
}
