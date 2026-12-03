package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.carrotsearch.hppc.LongArrayList;
import com.graphhopper.reader.ReaderElement;
import com.graphhopper.reader.ReaderNode;
import com.graphhopper.reader.ReaderRelation;
import com.graphhopper.reader.ReaderWay;
import com.graphhopper.reader.osm.OSMInputFile;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import javax.xml.stream.XMLStreamException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OSM adapter. It converts OSM nodes, ways and restriction relations into the
 * same road features used by GeoJSON, Shapefile, GeoPackage and CSV.
 */
final class OsmRoadSourceAdapter extends AbstractRoadSourceAdapter {
    @Override
    public String format() {
        return RoadSourceFormat.OSM;
    }

    @Override
    public RoadSourceData read(Path file, CustomRoadNetworkProperties config) throws IOException {
        Map<Long, double[]> nodes = new HashMap<>();
        List<RoadFeature> features = new ArrayList<>();
        List<TurnRestrictionSpec> restrictions = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        try (OSMInputFile input = new OSMInputFile(file.toFile()).open()) {
            ReaderElement element;
            while ((element = input.getNext()) != null) {
                if (element.getType() == ReaderElement.Type.NODE) {
                    readNode((ReaderNode) element, nodes, warnings);
                } else if (element.getType() == ReaderElement.Type.WAY) {
                    readWay((ReaderWay) element, nodes, features, warnings, config);
                } else if (element.getType() == ReaderElement.Type.RELATION) {
                    readRestriction((ReaderRelation) element, restrictions, warnings);
                }
            }
        } catch (XMLStreamException e) {
            throw new IOException("Failed to parse OSM source: " + file.toAbsolutePath(), e);
        }

        return result(file, features, restrictions, warnings);
    }

    private void readNode(ReaderNode node, Map<Long, double[]> nodes, List<String> warnings) {
        if (!validCoordinate(node.getLat(), node.getLon())) {
            warnings.add("OSM 节点 " + node.getId() + " 坐标非法，已忽略");
            return;
        }
        nodes.put(node.getId(), new double[]{node.getLat(), node.getLon()});
    }

    private void readWay(ReaderWay way,
                         Map<Long, double[]> nodes,
                         List<RoadFeature> features,
                         List<String> warnings,
                         CustomRoadNetworkProperties config) {
        if (!isRoadWay(way)) {
            return;
        }
        LongArrayList nodeIds = way.getNodes();
        if (nodeIds.size() < 2) {
            return;
        }
        Map<String, String> tags = commonTags(way);
        applyConfiguredMappings(tags, config);
        tags.putIfAbsent(RoadSourceFeatureSupport.ROAD_ID_TAG, String.valueOf(way.getId()));
        tags.putIfAbsent("osm_id", String.valueOf(way.getId()));

        for (int i = 1; i < nodeIds.size(); i++) {
            long fromId = nodeIds.get(i - 1);
            long toId = nodeIds.get(i);
            double[] from = nodes.get(fromId);
            double[] to = nodes.get(toId);
            if (from == null || to == null) {
                warnings.add("OSM way " + way.getId() + " 引用了缺失节点 "
                        + (from == null ? fromId : toId) + "，该路段已忽略");
                continue;
            }
            if (!validCoordinate(from[0], from[1]) || !validCoordinate(to[0], to[1])) {
                warnings.add("OSM way " + way.getId() + " 包含非法坐标，该路段已忽略");
                continue;
            }

            RoadFeature feature = new RoadFeature(tags);
            feature.setFromNodeId(String.valueOf(fromId));
            feature.setToNodeId(String.valueOf(toId));
            feature.setFromCoordinate(from);
            feature.setToCoordinate(to);
            feature.getLines().add(new ArrayList<>(List.of(from.clone(), to.clone())));
            features.add(feature);
        }
    }

    private void readRestriction(ReaderRelation relation,
                                 List<TurnRestrictionSpec> restrictions,
                                 List<String> warnings) {
        if (!isRestrictionRelation(relation)) {
            return;
        }
        String from = null;
        String via = null;
        String to = null;
        boolean viaWay = false;
        for (ReaderRelation.Member member : relation.getMembers()) {
            String role = member.getRole() == null
                    ? "" : member.getRole().toLowerCase(Locale.ROOT);
            if ("from".equals(role) && member.getType() == ReaderElement.Type.NODE) {
                from = String.valueOf(member.getRef());
            } else if ("via".equals(role)) {
                if (member.getType() == ReaderElement.Type.NODE) {
                    via = String.valueOf(member.getRef());
                } else if (member.getType() == ReaderElement.Type.WAY) {
                    viaWay = true;
                }
            } else if ("to".equals(role) && member.getType() == ReaderElement.Type.NODE) {
                to = String.valueOf(member.getRef());
            }
        }
        if (from == null || via == null || to == null) {
            if (viaWay) {
                warnings.add("OSM 转向限制关系 " + relation.getId()
                        + " 使用 via-way，当前统一转向限制模型暂不支持");
            }
            return;
        }
        restrictions.add(new TurnRestrictionSpec(from, via, to, commonTags(relation)));
    }

    private boolean isRoadWay(ReaderWay way) {
        if (way.hasTag("highway")) {
            return !"yes".equalsIgnoreCase(way.getTag("area"));
        }
        return "ferry".equalsIgnoreCase(way.getTag("route"));
    }

    private boolean isRestrictionRelation(ReaderRelation relation) {
        if ("restriction".equalsIgnoreCase(relation.getTag("type"))) {
            return true;
        }
        return relation.getTags().keySet().stream()
                .anyMatch(key -> key.startsWith("restriction:"));
    }

    private Map<String, String> commonTags(ReaderElement element) {
        Map<String, String> tags = new LinkedHashMap<>();
        element.getTags().forEach((key, value) -> {
            if (key != null && value != null) {
                tags.put(key, String.valueOf(value));
            }
        });
        return tags;
    }

    private void applyConfiguredMappings(Map<String, String> tags,
                                         CustomRoadNetworkProperties config) {
        if (config.getPropertyMapping() != null) {
            config.getPropertyMapping().forEach((source, target) -> {
                String value = tags.get(source);
                if (value != null && target != null && !target.isBlank()) {
                    tags.put(target, value);
                }
            });
        }
        copyConfiguredTag(tags, config.getStableIdColumn(), RoadSourceFeatureSupport.ROAD_ID_TAG);
        copyConfiguredTag(tags, config.getRoadClassColumn(), "highway");
        copyConfiguredTag(tags, config.getSpeedColumn(), "maxspeed");
        copyConfiguredTag(tags, config.getDirectionColumn(), "oneway");
        copyConfiguredTag(tags, config.getAccessColumn(), "access");
        copyConfiguredTag(tags, config.getNameColumn(), "name");
    }

    private void copyConfiguredTag(Map<String, String> tags, String source, String target) {
        if (source == null || source.isBlank()) {
            return;
        }
        String value = tags.get(source);
        if (value != null && !value.isBlank()) {
            tags.put(target, value);
        }
    }

    private boolean validCoordinate(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
                && lat >= -90 && lat <= 90
                && lon >= -180 && lon <= 180;
    }

}
