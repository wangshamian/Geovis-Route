package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

abstract class AbstractRoadSourceAdapter implements RoadSourceAdapter {
    protected void requireFile(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Road source file not found: " + file.toAbsolutePath());
        }
    }

    protected RoadSourceData result(Path file, List<RoadFeature> features) {
        return new RoadSourceData(sourceId(file), format(), features, List.of(), List.of());
    }

    protected RoadSourceData result(Path file,
                                    List<RoadFeature> features,
                                    List<TurnRestrictionSpec> turnRestrictions,
                                    List<String> warnings) {
        return new RoadSourceData(sourceId(file), format(),
                features, turnRestrictions, warnings);
    }

    protected String sourceId(Path file) {
        String name = file.getFileName() == null ? format() : file.getFileName().toString();
        return "file:" + name;
    }
}
