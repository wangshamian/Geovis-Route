package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.csvreader.CsvReader;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKTReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CSV format adapter, including optional node and turn-restriction sidecars.
 */
final class CsvRoadSourceAdapter extends AbstractRoadSourceAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(CsvRoadSourceAdapter.class);

    @Override
    public String format() {
        return RoadSourceFormat.CSV;
    }

    @Override
    public RoadSourceData read(Path file, CustomRoadNetworkProperties config) throws IOException {
        requireFile(file);
        return result(file, readCsv(file, config));
    }

    List<TurnRestrictionSpec> readTurnRestrictions(Path file,
                                                   CustomRoadNetworkProperties config)
            throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException(
                    "Turn restriction file not found: " + file.toAbsolutePath());
        }
        CsvReader reader = new CsvReader(file.toString(),
                RoadSourceFeatureSupport.delimiter(config),
                RoadSourceFeatureSupport.charset(config));
        List<TurnRestrictionSpec> restrictions = new ArrayList<>();
        try {
            if (!reader.readHeaders()) {
                throw new IllegalArgumentException(
                        "Turn restriction CSV has no header row: " + file);
            }
            String[] headers = reader.getHeaders();
            while (reader.readRecord()) {
                Map<String, String> values = csvProperties(headers, reader);
                String from = RoadSourceFeatureSupport.value(values, null, List.of(
                        "from_node_id", "from_node", "from_id"));
                String via = RoadSourceFeatureSupport.value(values, null, List.of(
                        "via_node_id", "via_node", "via_id"));
                String to = RoadSourceFeatureSupport.value(values, null, List.of(
                        "to_node_id", "to_node", "to_id"));
                if (from == null || via == null || to == null) {
                    LOGGER.warn("跳过缺少 from/via/to 节点的转向限制行: {}", values);
                    continue;
                }
                restrictions.add(new TurnRestrictionSpec(
                        from.trim(), via.trim(), to.trim(), values));
            }
        } finally {
            reader.close();
        }
        return restrictions;
    }

    private List<RoadFeature> readCsv(Path file,
                                      CustomRoadNetworkProperties config) throws IOException {
        Map<String, double[]> nodes = readCsvNodes(file, config);
        CsvReader reader = new CsvReader(file.toString(),
                RoadSourceFeatureSupport.delimiter(config),
                RoadSourceFeatureSupport.charset(config));
        List<RoadFeature> features = new ArrayList<>();
        try {
            if (!reader.readHeaders()) {
                throw new IllegalArgumentException(
                        "CSV road source has no header row: " + file.toAbsolutePath());
            }
            String[] headers = reader.getHeaders();
            int row = 1;
            while (reader.readRecord()) {
                row++;
                Map<String, String> properties = csvProperties(headers, reader);
                RoadFeature road = RoadSourceFeatureSupport.roadFeature(properties, config);
                String fromId = RoadSourceFeatureSupport.value(
                        properties, config.getFromNodeColumn(),
                        RoadSourceFeatureSupport.FROM_NODE_ALIASES);
                String toId = RoadSourceFeatureSupport.value(
                        properties, config.getToNodeColumn(),
                        RoadSourceFeatureSupport.TO_NODE_ALIASES);
                road.setFromNodeId(fromId);
                road.setToNodeId(toId);
                road.setFromCoordinate(nodes.get(fromId));
                road.setToCoordinate(nodes.get(toId));

                String wkt = RoadSourceFeatureSupport.value(
                        properties, config.getGeometryColumn(),
                        RoadSourceFeatureSupport.GEOMETRY_ALIASES);
                if (wkt != null && !wkt.isBlank()) {
                    try {
                        Geometry geometry = new WKTReader().read(wkt);
                        RoadSourceFeatureSupport.addJtsGeometry(geometry, road);
                    } catch (ParseException e) {
                        LOGGER.warn("跳过无法解析的 CSV 几何: file={}, row={}, error={}",
                                file.getFileName(), row, e.getMessage());
                        continue;
                    }
                } else if (road.getFromCoordinate() != null
                        && road.getToCoordinate() != null) {
                    road.getLines().add(List.of(
                            road.getFromCoordinate(), road.getToCoordinate()));
                }

                if (!road.getLines().isEmpty()) {
                    if (road.getFromCoordinate() == null) {
                        road.setFromCoordinate(RoadSourceFeatureSupport.coordinate(
                                road.getLines().get(0), true));
                    }
                    if (road.getToCoordinate() == null) {
                        road.setToCoordinate(RoadSourceFeatureSupport.coordinate(
                                road.getLines().get(road.getLines().size() - 1), false));
                    }
                    features.add(road);
                }
            }
        } finally {
            reader.close();
        }
        return features;
    }

    private Map<String, double[]> readCsvNodes(Path edgesFile,
                                               CustomRoadNetworkProperties config)
            throws IOException {
        if (config.getNodesFile() == null || config.getNodesFile().isBlank()) {
            return Collections.emptyMap();
        }
        Path nodesFile = Path.of(config.getNodesFile());
        if (!nodesFile.isAbsolute()) {
            nodesFile = edgesFile.toAbsolutePath().getParent()
                    .resolve(nodesFile).normalize();
        }
        if (!Files.isRegularFile(nodesFile)) {
            throw new IllegalArgumentException("CSV node file not found: " + nodesFile);
        }

        Map<String, double[]> result = new HashMap<>();
        CsvReader reader = new CsvReader(nodesFile.toString(),
                RoadSourceFeatureSupport.delimiter(config),
                RoadSourceFeatureSupport.charset(config));
        try {
            if (!reader.readHeaders()) {
                throw new IllegalArgumentException(
                        "CSV node file has no header row: " + nodesFile);
            }
            String[] headers = reader.getHeaders();
            while (reader.readRecord()) {
                Map<String, String> values = csvProperties(headers, reader);
                String id = RoadSourceFeatureSupport.value(
                        values, config.getNodeIdColumn(),
                        RoadSourceFeatureSupport.NODE_ID_ALIASES);
                String lon = RoadSourceFeatureSupport.value(
                        values, config.getLongitudeColumn(),
                        RoadSourceFeatureSupport.LONGITUDE_ALIASES);
                String lat = RoadSourceFeatureSupport.value(
                        values, config.getLatitudeColumn(),
                        RoadSourceFeatureSupport.LATITUDE_ALIASES);
                if (id == null || lon == null || lat == null) {
                    continue;
                }
                result.put(id, new double[]{
                        Double.parseDouble(lat), Double.parseDouble(lon)});
            }
        } finally {
            reader.close();
        }
        return result;
    }

    private Map<String, String> csvProperties(String[] headers, CsvReader reader)
            throws IOException {
        Map<String, String> properties = new LinkedHashMap<>();
        for (int i = 0; i < headers.length; i++) {
            String name = RoadSourceFeatureSupport.cleanHeader(headers[i]);
            String value = reader.get(i);
            if (value != null && !value.isBlank()) {
                properties.put(name, value.trim());
            }
        }
        return properties;
    }
}
