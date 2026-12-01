package com.graphhopper.offroad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.graphhopper.offroad.util.GeoBounds;
import com.graphhopper.reader.dem.ElevationProvider;
import com.graphhopper.util.shapes.GHPoint;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class GeoTiffWaterConditionProviderTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final double LON = 121.44;
    private static final double LAT = 25.17;

    @Test
    void shouldComputeDepthFromBedAndWaterSurface() throws Exception {
        try (GeoTiffWaterConditionProvider provider =
                     new GeoTiffWaterConditionProvider(manifest(), "normal")) {
            WaterCondition condition = provider.getCondition(
                    LAT, LON, Instant.parse("2026-11-30T12:00:00+08:00"));

            assertThat(condition).isNotNull();
            assertThat(condition.bedElevationMeters()).isNotNull();
            assertThat(condition.waterSurfaceMeters()).isNotNull();
            assertThat(condition.waterDepthMeters()).isPositive();
            assertThat(condition.flowVelocityMps()).isNotNull();
            assertThat(condition.bedBearingKpa()).isNotNull();
            assertThat(condition.softness()).isNotNull();
        }
    }

    @Test
    void shouldChangeConditionsByScenario() throws Exception {
        try (GeoTiffWaterConditionProvider normal =
                     new GeoTiffWaterConditionProvider(manifest(), "normal");
             GeoTiffWaterConditionProvider highFlow =
                     new GeoTiffWaterConditionProvider(manifest(), "high-flow");
             GeoTiffWaterConditionProvider softBed =
                     new GeoTiffWaterConditionProvider(manifest(), "soft-bed")) {
            Instant time = Instant.parse("2026-11-30T12:00:00+08:00");
            WaterCondition normalCondition = normal.getCondition(LAT, LON, time);
            WaterCondition highFlowCondition = highFlow.getCondition(LAT, LON, time);
            WaterCondition softBedCondition = softBed.getCondition(LAT, LON, time);

            assertThat(highFlowCondition.flowVelocityMps())
                    .isGreaterThan(normalCondition.flowVelocityMps());
            assertThat(softBedCondition.bedBearingKpa())
                    .isLessThan(normalCondition.bedBearingKpa());
            assertThat(softBedCondition.softness())
                    .isGreaterThan(normalCondition.softness());
        }
    }

    @Test
    void shouldLoadTaiwanWideBathymetryDomain() throws Exception {
        Path root = taiwanWaterRoot();
        JsonNode manifest = OBJECT_MAPPER.readTree(root.resolve("manifest.json").toFile());
        JsonNode bbox = manifest.path("bbox");

        assertThat(bbox.get(0).asDouble()).isLessThanOrEqualTo(118.15);
        assertThat(bbox.get(1).asDouble()).isLessThanOrEqualTo(21.8);
        assertThat(bbox.get(2).asDouble()).isGreaterThanOrEqualTo(122.1);
        assertThat(bbox.get(3).asDouble()).isGreaterThanOrEqualTo(26.4);
        assertThat(manifest.path("resolution_m").asDouble()).isBetween(400.0, 500.0);

        try (GeoTiffWaterConditionProvider provider =
                     new GeoTiffWaterConditionProvider(root.resolve("manifest.json"), "normal")) {
            WaterCondition condition = provider.getCondition(
                    25.0, 122.0, Instant.parse("2026-11-30T12:00:00+08:00"));

            assertThat(condition).isNotNull();
            assertThat(condition.hasWater()).isTrue();
            assertThat(condition.bedElevationMeters()).isNegative();
            assertThat(condition.waterDepthMeters()).isPositive();
            assertThat(condition.source()).contains("GEBCO");
        }
    }

    @Test
    void shouldFindVectorCrossingAndEvaluateLimits() throws Exception {
        GeoJsonWaterCrossingProvider crossings = new GeoJsonWaterCrossingProvider(
                waterRoot().resolve("vectors/water_crossings.geojson"));
        JsonNode collection = OBJECT_MAPPER.readTree(
                waterRoot().resolve("vectors/water_crossings.geojson").toFile());
        JsonNode firstFeature = collection.path("features").get(0);
        JsonNode coordinates = firstFeature.path("geometry").path("coordinates");
        double lon = (coordinates.get(0).get(0).asDouble() + coordinates.get(1).get(0).asDouble()) / 2;
        double lat = (coordinates.get(0).get(1).asDouble() + coordinates.get(1).get(1).asDouble()) / 2;
        WaterCrossing crossing = crossings.findCrossing(lat, lon);

        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.8, 0, 10, 90, 3.2, 3.5, 8, 20, 8,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK, java.util.List.of(),
                1, Integer.MAX_VALUE, false,
                20, 1.2, 0.35, 12, 15, 0.15, 3.5, 0.1, 0.5);
        WaterCrossingEvaluation evaluation = new WaterCrossingEvaluator().evaluate(
                null, crossing, restrictions, 20,
                Instant.parse("2026-11-30T12:00:00+08:00"));

        assertThat(crossing).isNotNull();
        assertThat(crossing.id()).isEqualTo("ford-normal");
        assertThat(evaluation.blocked()).isFalse();
    }

    @Test
    void shouldBlockFlowBearingWidthAndSlopeCases() throws Exception {
        GeoJsonWaterCrossingProvider crossings = new GeoJsonWaterCrossingProvider(
                waterRoot().resolve("vectors/water_crossings.geojson"));
        WaterCrossingEvaluator evaluator = new WaterCrossingEvaluator();
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.8, 0, 10, 90, 3.2, 3.5, 8, 20, 8,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK, java.util.List.of(),
                1, Integer.MAX_VALUE, false,
                25, 1.2, 0.35, 12, 15, 0.15, 3.5, 0.1, 0.5);
        Instant time = Instant.parse("2026-11-30T12:00:00+08:00");

        assertThat(evaluateById("ford-high-flow", crossings, evaluator, restrictions, time).blocked())
                .isTrue();
        assertThat(evaluateById("ford-soft-bed", crossings, evaluator, restrictions, time).blocked())
                .isTrue();
        assertThat(evaluateById("culvert-narrow", crossings, evaluator, restrictions, time).blocked())
                .isTrue();
        assertThat(evaluateById("ford-steep-entry", crossings, evaluator, restrictions, time).blocked())
                .isTrue();
        assertThat(evaluateById("bridge-low-clearance", crossings, evaluator, restrictions, time).reasons())
                .anyMatch(reason -> reason.contains("净高"));
        assertThat(evaluateById("bridge-load-limited", crossings, evaluator, restrictions, time).reasons())
                .anyMatch(reason -> reason.contains("桥梁承载"));
        assertThat(evaluateById("ford-too-long", crossings, evaluator, restrictions, time).reasons())
                .anyMatch(reason -> reason.contains("涉水长度"));
    }

    @Test
    void shouldNotApplyFordBedConditionsToBridgeCrossings() throws Exception {
        GeoJsonWaterCrossingProvider crossings = new GeoJsonWaterCrossingProvider(
                waterRoot().resolve("vectors/water_crossings.geojson"));
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.8, 0, 10, 90, 3.2, 3.5, 8, 20, 8,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK, java.util.List.of(),
                1, Integer.MAX_VALUE, false,
                25, 1.2, 0.35, 12, 15, 0.15, 3.5, 0.1, 0.5);

        WaterCrossingEvaluation evaluation = evaluateById(
                "bridge-load-limited", crossings, new WaterCrossingEvaluator(), restrictions,
                Instant.parse("2026-11-30T12:00:00+08:00"));

        assertThat(evaluation.reasons())
                .noneMatch(reason -> reason.contains("河床"));
        assertThat(evaluation.reasons())
                .noneMatch(reason -> reason.contains("入口坡度"));
    }

    @Test
    void shouldApplyDynamicCrossingsInsideOffRoadGridBuild() throws Exception {
        double[] point = crossingMidpoint("ford-deep");
        GeoJsonWaterCrossingProvider crossings = new GeoJsonWaterCrossingProvider(
                waterRoot().resolve("vectors/water_crossings.geojson"));
        MilitaryRestrictions restrictions = new MilitaryRestrictions(
                30, 0.8, 0, 10, 90, 3.2, 3.5, 8, 20, 8,
                false, MilitaryRestrictions.DATA_POLICY_BLOCK, java.util.List.of(),
                1, Integer.MAX_VALUE, false,
                25, 1.2, 0.35, 12, 15, 0.15, 3.5, 0.1, 0.5);
        try (GeoTiffWaterConditionProvider water =
                     new GeoTiffWaterConditionProvider(manifest(), "normal")) {
            OffRoader offRoader = new OffRoader(ElevationProvider.NOOP);
            offRoader.setWaterConditionProvider(water);
            offRoader.setWaterCrossingProvider(crossings);
            offRoader.setWaterObservationTime(Instant.parse("2026-11-30T12:00:00+08:00"));
            offRoader.setMilitaryRestrictions(restrictions);
            GHPoint start = new GHPoint(point[1] - 0.001, point[0] - 0.001);
            GHPoint end = new GHPoint(point[1] + 0.001, point[0] + 0.001);
            GeoBounds bounds = new GeoBounds(
                    point[0] - 0.002, point[0] + 0.002,
                    point[1] - 0.002, point[1] + 0.002);

            var grids = offRoader.createOffRoadGrids(
                    bounds, 20, ElevationProvider.NOOP, start, end, 10_000,
                    System.currentTimeMillis() + 10_000, 10_000);

            assertThat(grids).anyMatch(grid -> grid.waterCrossingEvaluation != null
                    && "ford-deep".equals(grid.waterCrossingEvaluation.crossingId())
                    && grid.waterCrossingEvaluation.blocked());
        }
    }

    private WaterCrossingEvaluation evaluateById(String id, GeoJsonWaterCrossingProvider provider,
                                                 WaterCrossingEvaluator evaluator,
                                                 MilitaryRestrictions restrictions,
                                                 Instant time) {
        double[] point = crossingMidpoint(id);
        WaterCrossing crossing = provider.findCrossing(point[1], point[0]);
        assertThat(crossing).isNotNull();
        return evaluator.evaluate(null, crossing, restrictions, 20, time);
    }

    private double[] crossingMidpoint(String id) {
        try {
            JsonNode features = OBJECT_MAPPER.readTree(
                    waterRoot().resolve("vectors/water_crossings.geojson").toFile()).path("features");
            for (JsonNode feature : features) {
                if (!id.equals(feature.path("properties").path("id").asText())) {
                    continue;
                }
                JsonNode coordinates = feature.path("geometry").path("coordinates");
                return new double[]{
                        (coordinates.get(0).get(0).asDouble()
                                + coordinates.get(1).get(0).asDouble()) / 2,
                        (coordinates.get(0).get(1).asDouble()
                                + coordinates.get(1).get(1).asDouble()) / 2
                };
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalArgumentException("Missing crossing: " + id);
    }

    private Path manifest() {
        return waterRoot().resolve("manifest.json");
    }

    private Path taiwanWaterRoot() {
        Path inRepository = Path.of("data/military-offroad/water/taiwan-dynamic-water");
        return Files.exists(inRepository)
                ? inRepository
                : Path.of("../data/military-offroad/water/taiwan-dynamic-water");
    }

    private Path waterRoot() {
        Path inRepository = Path.of("data/military-offroad/water/taiwan-dynamic-water");
        return Files.exists(inRepository)
                ? inRepository
                : Path.of("../data/military-offroad/water/taiwan-dynamic-water");
    }
}
