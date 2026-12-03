package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Format dispatcher for the unified road-source model.
 */
public final class UnifiedRoadSourceReader {
    private final GeoJsonRoadSourceAdapter geoJsonAdapter = new GeoJsonRoadSourceAdapter();
    private final CsvRoadSourceAdapter csvAdapter = new CsvRoadSourceAdapter();
    private final Map<String, RoadSourceAdapter> adapters = Map.of(
            RoadSourceFormat.OSM, new OsmRoadSourceAdapter(),
            RoadSourceFormat.SHAPEFILE, new ShapefileRoadSourceAdapter(),
            RoadSourceFormat.GEOJSON, geoJsonAdapter,
            RoadSourceFormat.GEOPACKAGE, new GeoPackageRoadSourceAdapter(),
            RoadSourceFormat.CSV, csvAdapter);

    public RoadSourceData read(CustomRoadNetworkProperties config) throws IOException {
        Path file = Path.of(config.getFile()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Road source file not found: " + file);
        }
        String format = RoadSourceFormat.resolve(file, config.getFormat());
        if (!RoadSourceFormat.isSupported(format)) {
            throw new IllegalArgumentException("Unsupported road source format: " + format);
        }

        RoadSourceAdapter adapter = adapters.get(format);
        if (adapter == null) {
            throw new IllegalArgumentException("No road source adapter for format: " + format);
        }
        RoadSourceData data = adapter.read(file, config);
        List<TurnRestrictionSpec> restrictions = new ArrayList<>(data.turnRestrictions());
        List<String> warnings = new ArrayList<>(data.warnings());
        appendSidecarRestrictions(file, config, restrictions, warnings);
        appendAdapterWarnings(format, config, warnings);
        return new RoadSourceData(data.sourceId(), format,
                data.features(), restrictions, warnings);
    }

    public RoadSourceStats inspect(CustomRoadNetworkProperties config) throws IOException {
        return read(config).stats();
    }

    public List<RoadFeature> readGeoJson(String geoJson, CustomRoadNetworkProperties config) {
        return geoJsonAdapter.readGeoJson(geoJson, config);
    }

    public String detectFormat(CustomRoadNetworkProperties config) {
        if (config.getFile() == null || config.getFile().isBlank()) {
            return RoadSourceFormat.normalize(config.getFormat());
        }
        return RoadSourceFormat.resolve(Path.of(config.getFile()), config.getFormat());
    }

    private void appendSidecarRestrictions(Path file,
                                           CustomRoadNetworkProperties config,
                                           List<TurnRestrictionSpec> restrictions,
                                           List<String> warnings) throws IOException {
        if (config.getTurnRestrictionsFile() == null
                || config.getTurnRestrictionsFile().isBlank()) {
            return;
        }
        Path restrictionFile = Path.of(config.getTurnRestrictionsFile());
        if (!restrictionFile.isAbsolute()) {
            restrictionFile = file.getParent().resolve(restrictionFile).normalize();
        }
        if (!Files.isRegularFile(restrictionFile)) {
            warnings.add("转向限制文件不存在: " + restrictionFile);
            return;
        }
        restrictions.addAll(csvAdapter.readTurnRestrictions(restrictionFile, config));
    }

    private void appendAdapterWarnings(String format,
                                       CustomRoadNetworkProperties config,
                                       List<String> warnings) {
        if (config.getLayer() != null && !config.getLayer().isBlank()
                && !RoadSourceFormat.SHAPEFILE.equals(format)
                && !RoadSourceFormat.GEOPACKAGE.equals(format)) {
            warnings.add("当前格式不使用 layer 参数，已忽略: " + config.getLayer());
        }
        if (config.getNodesFile() != null && !config.getNodesFile().isBlank()
                && !RoadSourceFormat.CSV.equals(format)) {
            warnings.add("当前格式不使用 nodes_file 参数，已忽略");
        }
    }

}
