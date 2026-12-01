/*  This file is part of Openrouteservice.
 *
 *  Openrouteservice is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version 2.1
 *  of the License, or (at your option) any later version.

 *  This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.

 *  You should have received a copy of the GNU Lesser General Public License along with this library;
 *  if not, see <https://www.gnu.org/licenses/>.
 */
package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.util.EdgeIteratorState;
import org.heigit.geovisroute.config.profile.ExtendedStorageProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.heigit.geovisroute.plugins.PluginManager;
import org.heigit.geovisroute.routing.RoutingProfileType;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.builders.GraphStorageBuilder;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.builders.HereTrafficGraphStorageBuilder;
import org.heigit.geovisroute.util.ProfileTools;
import org.locationtech.jts.geom.Coordinate;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

public class GraphProcessContext {
    private static final Logger LOGGER = Logger.getLogger(GraphProcessContext.class.getName());
    private List<GraphStorageBuilder> storageBuilders;
    private GraphStorageBuilder[] arrStorageBuilders;
    private int trafficArrStorageBuilderLocation = -1;
    private final Set<String> disabledStorageBuilders = ConcurrentHashMap.newKeySet();

    private final double maximumSpeedLowerBound;

    private boolean getElevationFromPreprocessedData;

    public GraphProcessContext(ProfileProperties profile) throws Exception {
        PluginManager<GraphStorageBuilder> mgrGraphStorageBuilders = PluginManager.getPluginManager(GraphStorageBuilder.class);
        if (profile.getBuild().getExtStorages() != null) {
            if (profile.getBuild().getExtStorages().containsKey("HereTraffic")) {
                ExtendedStorageProperties parameters;
                try {
                    parameters = profile.getBuild().getExtStorages().get("HereTraffic");
                    parameters.setGhProfile(ProfileTools.makeProfileName(RoutingProfileType.getEncoderName(RoutingProfileType.getFromString(profile.getEncoderName().toString())), "fastest", Boolean.TRUE.equals(profile.getBuild().getEncoderOptions().getTurnCosts())));
                } catch (ClassCastException e) {
                    throw new UnsupportedOperationException("GraphStorageBuilder configuration object is malformed.");
                }
            }
            storageBuilders = mgrGraphStorageBuilders.createInstances(profile.getBuild().getExtStorages());
        }
        maximumSpeedLowerBound = profile.getBuild().getMaximumSpeedLowerBound() == null ? 80 : profile.getBuild().getMaximumSpeedLowerBound();
    }

    GraphProcessContext(List<GraphStorageBuilder> storageBuilders) {
        this.storageBuilders = storageBuilders;
        this.maximumSpeedLowerBound = 80;
    }

    public void initArrays() {
        if (storageBuilders != null && !storageBuilders.isEmpty()) {
            arrStorageBuilders = new GraphStorageBuilder[storageBuilders.size()];
            arrStorageBuilders = storageBuilders.toArray(arrStorageBuilders);
        }
    }

    public void processWay(ReaderWay way) {
        try {
            if (arrStorageBuilders != null) {
                for (GraphStorageBuilder builder : arrStorageBuilders) {
                    processWaySafely(builder, way);
                }
            }
        } catch (Exception ex) {
            LOGGER.warning(ex.getMessage() + "。Way id = " + way.getId());
        }
    }

    /**
     * 将读取到的 way 及其几何（LineString）传递给图存储构建器。
     *
     * @param way      way 的 OSM 数据（含 tags）
     * @param coords   linestring 的坐标
     * @param nodeTags way 上各节点的 tags
     */
    public void processWay(ReaderWay way, Coordinate[] coords, Map<Integer, Map<String, String>> nodeTags, Coordinate[] allCoordinates) {
        try {
            if (arrStorageBuilders != null) {
                int nStorages = arrStorageBuilders.length;
                if (nStorages > 0) {
                    for (int i = 0; i < nStorages; ++i) {
                        if (trafficArrStorageBuilderLocation == -1 && arrStorageBuilders[i].getName().equals(HereTrafficGraphStorageBuilder.BUILDER_NAME)) {
                            trafficArrStorageBuilderLocation = i;
                        }
                        processWaySafely(arrStorageBuilders[i], way, coords, nodeTags, allCoordinates);
                    }
                    if (trafficArrStorageBuilderLocation >= 0) {
                        processWaySafely(arrStorageBuilders[trafficArrStorageBuilderLocation],
                                way, allCoordinates, nodeTags, allCoordinates);
                    }
                }
            }
        } catch (Exception ex) {
            LOGGER.warning(ex.getMessage() + "。Way id = " + way.getId());
        }
    }

    public void processEdge(ReaderWay way, EdgeIteratorState edge) {
        if (arrStorageBuilders != null) {
            for (GraphStorageBuilder builder : arrStorageBuilders) {
                processEdgeSafely(builder, way, edge, null);
            }
        }
    }

    public void processEdge(ReaderWay way, EdgeIteratorState edge, Coordinate[] coords) {
        if (arrStorageBuilders != null) {
            for (GraphStorageBuilder builder : arrStorageBuilders) {
                processEdgeSafely(builder, way, edge, coords);
            }
        }
    }

    public void finish() {
        if (arrStorageBuilders != null) {
            for (GraphStorageBuilder builder : arrStorageBuilders) {
                if (disabledStorageBuilders.contains(builderKey(builder))) {
                    continue;
                }
                try {
                    builder.finish();
                } catch (RuntimeException ex) {
                    disableStorageBuilder(builder, "finish", ex);
                }
            }
        }
    }

    private void processWaySafely(GraphStorageBuilder builder, ReaderWay way) {
        if (disabledStorageBuilders.contains(builderKey(builder))) {
            return;
        }
        try {
            builder.processWay(way);
        } catch (RuntimeException ex) {
            disableStorageBuilder(builder, "processWay", ex);
        }
    }

    private void processWaySafely(GraphStorageBuilder builder, ReaderWay way,
                                  Coordinate[] coords, Map<Integer, Map<String, String>> nodeTags,
                                  Coordinate[] allCoordinates) {
        if (disabledStorageBuilders.contains(builderKey(builder))) {
            return;
        }
        try {
            builder.processWay(way, coords, nodeTags);
        } catch (RuntimeException ex) {
            disableStorageBuilder(builder, "processWay", ex);
        }
    }

    private void processEdgeSafely(GraphStorageBuilder builder, ReaderWay way,
                                   EdgeIteratorState edge, Coordinate[] coords) {
        if (disabledStorageBuilders.contains(builderKey(builder))) {
            return;
        }
        try {
            if (coords == null) {
                builder.processEdge(way, edge);
            } else {
                builder.processEdge(way, edge, coords);
            }
        } catch (RuntimeException ex) {
            disableStorageBuilder(builder, "processEdge", ex);
        }
    }

    private void disableStorageBuilder(GraphStorageBuilder builder, String phase, RuntimeException ex) {
        String key = builderKey(builder);
        if (disabledStorageBuilders.add(key)) {
            LOGGER.warning("图扩展 " + key + " 在 " + phase
                    + " 阶段不可用，已跳过该扩展，不影响基础路网建图: " + ex.getMessage());
        }
    }

    private String builderKey(GraphStorageBuilder builder) {
        try {
            String name = builder.getName();
            if (name != null && !name.isBlank()) {
                return name;
            }
        } catch (RuntimeException ignored) {
            // Fall back to the builder class name below.
        }
        return builder.getClass().getSimpleName();
    }

    public List<GraphStorageBuilder> getStorageBuilders() {
        return storageBuilders;
    }

    public double getMaximumSpeedLowerBound() {
        return maximumSpeedLowerBound;
    }

    public void setGetElevationFromPreprocessedData(boolean getElevationFromPreprocessedData) {
        this.getElevationFromPreprocessedData = getElevationFromPreprocessedData;
    }

    public boolean getElevationFromPreprocessedData() {
        return getElevationFromPreprocessedData;
    }
}
