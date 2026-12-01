package org.heigit.geovisroute.api.controllers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.graphhopper.offroad.MilitaryRestrictions;
import com.graphhopper.offroad.MilitaryVehicleType;
import org.heigit.geovisroute.api.config.ApiEngineProperties;
import org.heigit.geovisroute.api.config.OffRoadProperties;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OffRoadAPIMilitaryRestrictionsTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void shouldParseMilitaryAndHybridConstraints() throws Exception {
        OffRoadAPI.OffRoadRequest request = OBJECT_MAPPER.readValue("""
                {
                  "coordinates": [[121.0, 25.0], [121.1, 25.1]],
                  "grid_interval": 50,
                  "max_slope": 20,
                  "vehicle": "military-hybrid",
                  "military_type": "tracked",
                  "restrictions": {
                    "maximum_gradient": 50,
                    "maximum_ford_depth": 1.1,
                    "maximum_bridge_load": 45,
                    "height": 3.4,
                    "width": 3.2,
                    "weight": 35,
                    "axleload": 12,
                    "hazmat": true,
                    "maximum_ford_length": 25,
                    "maximum_flow_velocity_mps": 1.2,
                    "maximum_bed_softness": 0.35,
                    "maximum_entry_slope": 12,
                    "maximum_exit_slope": 15,
                    "maximum_water_rise_m_per_h": 0.15,
                    "minimum_crossing_width_m": 3.5,
                    "safety_margin_depth_m": 0.1,
                    "safety_margin_width_m": 0.5,
                    "data_policy": "block"
                  },
                  "hybrid_constraints": {
                    "max_offroad_ratio": 0.4,
                    "max_mode_switches": 3,
                    "allow_offroad_bypass": false
                  },
                  "water_model": {
                    "domain": "taiwan-dynamic-water",
                    "scenario": "rising-water",
                    "observation_time": "2026-11-30T12:00:00+08:00",
                    "water_surface_mode": "scenario",
                    "data_policy": "block"
                  },
                  "avoid_polygons": {
                    "type": "Polygon",
                    "coordinates": [[
                      [121.02, 25.02],
                      [121.03, 25.02],
                      [121.03, 25.03],
                      [121.02, 25.02]
                    ]]
                  }
                }
                """, OffRoadAPI.OffRoadRequest.class);

        OffRoadAPI api = new OffRoadAPI(
                new ApiEngineProperties(), new OffRoadProperties(), "", "", "", "");
        MilitaryRestrictions restrictions = api.buildMilitaryRestrictions(
                request, MilitaryVehicleType.TRACKED, "military-hybrid", true);

        assertThat(restrictions.maximumGradientPercent()).isEqualTo(50);
        assertThat(restrictions.maximumFordDepthMeters()).isEqualTo(1.1);
        assertThat(restrictions.maximumBridgeLoadTons()).isEqualTo(45);
        assertThat(restrictions.hazmat()).isTrue();
        assertThat(restrictions.maximumFordLengthMeters()).isEqualTo(25);
        assertThat(restrictions.maximumFlowVelocityMps()).isEqualTo(1.2);
        assertThat(restrictions.maximumBedSoftness()).isEqualTo(0.35);
        assertThat(restrictions.maximumEntrySlopeDegrees()).isEqualTo(12);
        assertThat(restrictions.maximumExitSlopeDegrees()).isEqualTo(15);
        assertThat(restrictions.maximumWaterRiseMetersPerHour()).isEqualTo(0.15);
        assertThat(restrictions.minimumCrossingWidthMeters()).isEqualTo(3.5);
        assertThat(restrictions.safetyMarginDepthMeters()).isEqualTo(0.1);
        assertThat(restrictions.safetyMarginWidthMeters()).isEqualTo(0.5);
        assertThat(restrictions.blockOnMissingData()).isTrue();
        assertThat(restrictions.maxOffroadRatio()).isEqualTo(0.4);
        assertThat(restrictions.maxModeSwitches()).isEqualTo(3);
        assertThat(restrictions.allowOffroadBypass()).isFalse();
        assertThat(restrictions.avoidAreas()).hasSize(1);
        assertThat(request.waterModel().domain()).isEqualTo("taiwan-dynamic-water");
        assertThat(request.waterModel().scenario()).isEqualTo("rising-water");
        assertThat(request.waterModel().waterSurfaceMode()).isEqualTo("scenario");
        assertThat(request.waterModel().dataPolicy()).isEqualTo("block");
        assertThat(restrictions.effectiveMaxSlopeDegrees(20)).isCloseTo(20,
                org.assertj.core.data.Offset.offset(0.001));
    }

    @Test
    void shouldRejectInvalidDataPolicy() throws Exception {
        OffRoadAPI.OffRoadRequest request = OBJECT_MAPPER.readValue("""
                {
                  "coordinates": [[121.0, 25.0], [121.1, 25.1]],
                  "grid_interval": 50,
                  "max_slope": 20,
                  "vehicle": "military-hybrid",
                  "restrictions": {"data_policy": "ignore"}
                }
                """, OffRoadAPI.OffRoadRequest.class);
        OffRoadAPI api = new OffRoadAPI(
                new ApiEngineProperties(), new OffRoadProperties(), "", "", "", "");

        assertThatThrownBy(() -> api.buildMilitaryRestrictions(
                request, MilitaryVehicleType.WHEELED, "military-hybrid", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("data_policy");
    }

    @Test
    void shouldInferMilitaryTypeFromOffroadVehicle() throws Exception {
        OffRoadAPI.OffRoadRequest request = OBJECT_MAPPER.readValue("""
                {
                  "coordinates": [[121.0, 25.0], [121.1, 25.1]],
                  "grid_interval": 50,
                  "max_slope": 20,
                  "vehicle": "military-tracked"
                }
                """, OffRoadAPI.OffRoadRequest.class);
        OffRoadAPI api = new OffRoadAPI(
                new ApiEngineProperties(), new OffRoadProperties(), "", "", "", "");

        MilitaryVehicleType type = api.resolveMilitaryVehicleType(
                request.militaryType(), request.vehicle());
        MilitaryRestrictions restrictions = api.buildMilitaryRestrictions(
                request, type, request.vehicle(), false);

        assertThat(type).isEqualTo(MilitaryVehicleType.TRACKED);
        assertThat(restrictions.maximumGradientPercent()).isEqualTo(57.7);
        assertThat(restrictions.maximumFordDepthMeters()).isEqualTo(1.0);
    }

    @Test
    void shouldLoadTaiwanWideDynamicWaterRuntime() throws Exception {
        OffRoadAPI api = new OffRoadAPI(
                new ApiEngineProperties(), new OffRoadProperties(), "", "", "", "");
        Path root = Path.of("data/military-offroad/water");
        ReflectionTestUtils.setField(api, "waterModelRoot",
                Files.exists(root) ? root.toString() : "../data/military-offroad/water");

        OffRoadAPI.WaterRuntime runtime = api.createWaterRuntime(
                new OffRoadAPI.WaterModelRequest(
                        "taiwan-dynamic-water",
                        "normal",
                        "2026-11-30T12:00:00+08:00",
                        "scenario",
                        "block"));
        try {
            var condition = runtime.conditionProvider().getCondition(
                    25.0, 122.0, runtime.observationTime());
            assertThat(condition).isNotNull();
            assertThat(condition.hasWater()).isTrue();
            assertThat(condition.bedElevationMeters()).isNegative();
        } finally {
            runtime.close();
        }
    }
}
