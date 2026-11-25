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
package org.heigit.geovisroute.routing.graphhopper.extensions.edgefilters;

import com.graphhopper.routing.querygraph.EdgeIteratorStateHelper;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.MaxAxleLoad;
import com.graphhopper.routing.ev.MaxHeight;
import com.graphhopper.routing.ev.MaxLength;
import com.graphhopper.routing.ev.MaxWeight;
import com.graphhopper.routing.ev.MaxWidth;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.storage.BaseGraph;
import com.graphhopper.util.EdgeIteratorState;
import org.heigit.geovisroute.routing.graphhopper.extensions.HeavyVehicleAttributes;
import org.heigit.geovisroute.routing.graphhopper.extensions.VehicleDimensionRestrictions;
import org.heigit.geovisroute.routing.graphhopper.extensions.VehicleLoadCharacteristicsFlags;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.GraphStorageUtils;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.HeavyVehicleAttributesGraphStorage;
import org.heigit.geovisroute.routing.parameters.VehicleParameters;

import java.util.ArrayList;

public class HeavyVehicleEdgeFilter implements EdgeFilter {
    private final int vehicleType;
    private final boolean hasHazmat;
    private final HeavyVehicleAttributesGraphStorage gsHeavyVehicles;
    private final float[] restrictionValues;
    private final double[] retValues;
    private final Integer[] indexValues;
    private final Integer[] indexLocs;
    private final int restCount;
    private final DecimalEncodedValue[] encodedRestrictions =
            new DecimalEncodedValue[VehicleDimensionRestrictions.COUNT];

    public HeavyVehicleEdgeFilter(int vehicleType, VehicleParameters vehicleParams, BaseGraph baseGraph) {
        this(vehicleType, vehicleParams,
                GraphStorageUtils.getGraphExtension(baseGraph, HeavyVehicleAttributesGraphStorage.class), null);
    }

    public HeavyVehicleEdgeFilter(int vehicleType, VehicleParameters vehicleParams, HeavyVehicleAttributesGraphStorage hgvStorage) {
        this(vehicleType, vehicleParams, hgvStorage, null);
    }

    public HeavyVehicleEdgeFilter(int vehicleType, VehicleParameters vehicleParams, BaseGraph baseGraph,
                                  EncodingManager encodingManager) {
        this(vehicleType, vehicleParams,
                GraphStorageUtils.getGraphExtension(baseGraph, HeavyVehicleAttributesGraphStorage.class),
                encodingManager);
    }

    private HeavyVehicleEdgeFilter(int vehicleType, VehicleParameters vehicleParams,
                                   HeavyVehicleAttributesGraphStorage hgvStorage,
                                   EncodingManager encodingManager) {
        float[] vehicleAttrs = new float[VehicleDimensionRestrictions.COUNT];

        if (vehicleParams != null) {
            this.hasHazmat = VehicleLoadCharacteristicsFlags.isSet(vehicleParams.getLoadCharacteristics(), VehicleLoadCharacteristicsFlags.HAZMAT);

            vehicleAttrs[VehicleDimensionRestrictions.MAX_HEIGHT] = (float) vehicleParams.getHeight();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_WIDTH] = (float) vehicleParams.getWidth();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_WEIGHT] = (float) vehicleParams.getWeight();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_LENGTH] = (float) vehicleParams.getLength();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_AXLE_LOAD] = (float) vehicleParams.getAxleload();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_GRADIENT] = (float) vehicleParams.getGradient();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_FORD_DEPTH] = (float) vehicleParams.getFordDepth();
            vehicleAttrs[VehicleDimensionRestrictions.MAX_BRIDGE_LOAD] = (float) vehicleParams.getBridgeLoad();
        } else {
            this.hasHazmat = false;
        }

        ArrayList<Integer> idx = new ArrayList<>();
        ArrayList<Integer> idxl = new ArrayList<>();

        for (int i = 0; i < VehicleDimensionRestrictions.COUNT; i++) {
            float value = vehicleAttrs[i];
            if (value > 0) {
                idx.add(i);
                idxl.add(i);
            }
        }

        retValues = new double[VehicleDimensionRestrictions.COUNT];

        this.restrictionValues = vehicleAttrs;
        this.indexValues = idx.toArray(new Integer[0]);
        this.indexLocs = idxl.toArray(new Integer[0]);
        this.restCount = indexValues.length;

        this.vehicleType = vehicleType;

        this.gsHeavyVehicles = hgvStorage;
        if (encodingManager != null) {
            encodedRestrictions[VehicleDimensionRestrictions.MAX_HEIGHT] =
                    getDecimalEncodedValue(encodingManager, MaxHeight.KEY);
            encodedRestrictions[VehicleDimensionRestrictions.MAX_WIDTH] =
                    getDecimalEncodedValue(encodingManager, MaxWidth.KEY);
            encodedRestrictions[VehicleDimensionRestrictions.MAX_WEIGHT] =
                    getDecimalEncodedValue(encodingManager, MaxWeight.KEY);
            encodedRestrictions[VehicleDimensionRestrictions.MAX_LENGTH] =
                    getDecimalEncodedValue(encodingManager, MaxLength.KEY);
            encodedRestrictions[VehicleDimensionRestrictions.MAX_AXLE_LOAD] =
                    getDecimalEncodedValue(encodingManager, MaxAxleLoad.KEY);
        }
    }

    @Override
    public boolean accept(EdgeIteratorState iter) {
        int edgeId = EdgeIteratorStateHelper.getOriginalEdge(iter);

        if (gsHeavyVehicles != null) {
            int vt = gsHeavyVehicles.getEdgeVehicleType(edgeId);

            // 针对给定车辆类型的通行限制
            if (vt != HeavyVehicleAttributes.UNKNOWN && isVehicleType(vt, vehicleType)) {
                    return false;
            }

            if (hasHazmat && isVehicleType(vt, HeavyVehicleAttributes.HAZMAT)) {
                return false;
            }

            if (restCount != 0) {
                if (restCount == 1) {
                    double value = gsHeavyVehicles.getEdgeRestrictionValue(edgeId, indexValues[0]);
                    return passes(indexValues[0], value, restrictionValues[indexLocs[0]]);
                } else {
                    if (gsHeavyVehicles.getEdgeRestrictionValues(edgeId, retValues)) {
                        for (int i = 0; i < restCount; i++) {
                            if (!passes(indexLocs[i], retValues[indexLocs[i]], restrictionValues[indexLocs[i]])) {
                                return false;
                            }
                        }
                    }
                }
            }
            return true;
        }

        // 加载已有图时可能没有挂载扩展存储，此时回退到已编码到边上的限制字段。
        for (int i = 0; i < restCount; i++) {
            int index = indexLocs[i];
            DecimalEncodedValue encodedValue = encodedRestrictions[index];
            if (encodedValue != null && !passes(index, iter.get(encodedValue), restrictionValues[index])) {
                return false;
            }
        }
        return true;
    }

    private DecimalEncodedValue getDecimalEncodedValue(EncodingManager encodingManager, String key) {
        return encodingManager.hasEncodedValue(key)
                ? encodingManager.getDecimalEncodedValue(key)
                : null;
    }

    private boolean isVehicleType(int vt, int vehicleType) {
        return (vt & vehicleType) == vehicleType;
    }

    /**
     * 判断车辆是否满足单条边的限制值。
     * 限高/限宽/限重/限长/轴荷/桥梁承载：边值表示上限，车辆值不得大于边值。
     * 坡度/涉水深度：边值表示道路实际坡度或水深，车辆能力不得小于边值。
     */
    private boolean passes(int index, double edgeValue, double vehicleValue) {
        if (edgeValue <= 0) {
            return true;
        }
        if (index == VehicleDimensionRestrictions.MAX_GRADIENT
                || index == VehicleDimensionRestrictions.MAX_FORD_DEPTH) {
            return vehicleValue >= edgeValue;
        }
        return edgeValue >= vehicleValue;
    }
}
