package org.heigit.geovisroute.routing.graphhopper.extensions;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Single entry point for road-source format normalization and detection.
 */
public final class RoadSourceFormat {
    public static final String OSM = "osm";
    public static final String SHAPEFILE = "shapefile";
    public static final String GEOJSON = "geojson";
    public static final String GEOPACKAGE = "geopackage";
    public static final String CSV = "csv";

    private static final List<String> SUPPORTED =
            List.of(OSM, SHAPEFILE, GEOJSON, GEOPACKAGE, CSV);

    private RoadSourceFormat() {
    }

    public static String resolve(Path file, String configuredFormat) {
        String detected = detect(file);
        if (!detected.isBlank()) {
            return detected;
        }
        return normalize(configuredFormat);
    }

    public static String detect(Path file) {
        if (file == null || file.getFileName() == null) {
            return "";
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".pbf") || name.endsWith(".osm")
                || name.endsWith(".osm.gz") || name.endsWith(".osm.zip")) {
            return OSM;
        }
        if (name.endsWith(".shp")) {
            return SHAPEFILE;
        }
        if (name.endsWith(".geojson") || name.endsWith(".json")) {
            return GEOJSON;
        }
        if (name.endsWith(".gpkg")) {
            return GEOPACKAGE;
        }
        if (name.endsWith(".csv")) {
            return CSV;
        }
        return "";
    }

    public static String normalize(String format) {
        if (format == null || format.isBlank()) {
            return "";
        }
        return switch (format.trim().toLowerCase(Locale.ROOT)) {
            case "osm", "pbf" -> OSM;
            case "shp", "shapefile" -> SHAPEFILE;
            case "json", "geojson" -> GEOJSON;
            case "gpkg", "geopackage" -> GEOPACKAGE;
            case "csv" -> CSV;
            default -> format.trim().toLowerCase(Locale.ROOT);
        };
    }

    public static boolean isSupported(String format) {
        return SUPPORTED.contains(normalize(format));
    }

    public static List<String> supportedFormats() {
        return SUPPORTED;
    }
}
