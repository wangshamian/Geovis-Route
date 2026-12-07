package org.heigit.geovisroute.api.buildsource;

import org.heigit.geovisroute.common.EncoderNameEnum;
import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.config.profile.CustomRoadSourceProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.heigit.geovisroute.routing.RoutingProfileManagerStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BuildSourceServiceTest {

    @Test
    void shouldSaveValidateAndApplyMultipleOsmAndVectorSources(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("region.osm.pbf");
        Path secondOsm = tempDir.resolve("district.osm.pbf");
        Path geopackage = tempDir.resolve("roads.gpkg");
        Files.write(osm, new byte[]{1, 2, 3});
        Files.write(secondOsm, new byte[]{7, 8, 9});
        Files.write(geopackage, new byte[]{4, 5, 6});

        EngineProperties engineProperties = engineProperties();
        engineProperties.getProfileDefault().getBuild().setSourceFile(osm);
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(
                source("osm-source", "osm", osm, null, null),
                source("osm-source-2", "osm", secondOsm, null, null),
                source("gpkg-source", "geopackage", geopackage, null, null)));

        BuildSourcePlan saved = service.savePlan(plan);

        assertThat(saved.getUpdatedAt()).isNotBlank();
        assertThat(service.validate(saved).isValid()).isTrue();
        assertThat(tempDir.resolve("build-sources/plan.json")).exists();

        service.applySavedPlanAtStartup();
        ProfileProperties profile = engineProperties.getProfiles().get("driving-car");
        assertThat(profile.getBuild().getSourceFile()).isEqualTo(osm.toAbsolutePath());
        assertThat(profile.getBuild().getAdditionalSourceFiles())
                .containsExactly(secondOsm.toAbsolutePath());
        assertThat(engineProperties.getProfileDefault().getBuild().getSourceFile()).isNull();
        assertThat(profile.getBuild().getCustomRoads()).isNotNull();
        assertThat(profile.getBuild().getCustomRoads().getSources())
                .extracting(CustomRoadSourceProperties::getFormat)
                .containsExactly("geopackage");
        CustomRoadSourceProperties vector =
                profile.getBuild().getCustomRoads().getSources().get(0);
        assertThat(vector.getFormat()).isEqualTo("geopackage");
        assertThat(vector.getFile()).isEqualTo(geopackage.toAbsolutePath().toString());
    }

    @Test
    void shouldRejectMissingSourceAndSupportCsvSidecars(@TempDir Path tempDir) throws Exception {
        Path csv = tempDir.resolve("edges.csv");
        Path nodes = tempDir.resolve("nodes.csv");
        Path restrictions = tempDir.resolve("turn-restrictions.csv");
        Files.writeString(csv, "from_node_id,to_node_id,wkt\nA,B,\"LINESTRING (120.1 23.1, 120.2 23.2)\"\n");
        Files.writeString(nodes, "node_id,lon,lat\nA,120.1,23.1\nB,120.2,23.2\n");
        Files.writeString(restrictions, "from_node_id,via_node_id,to_node_id,restriction\n");

        EngineProperties engineProperties = engineProperties();
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan valid = new BuildSourcePlan();
        valid.setProfiles(List.of("driving-car"));
        BuildDataSourceProperties csvSource = source("csv-source", "csv", csv, nodes, restrictions);
        valid.setSources(List.of(csvSource));
        assertThat(service.validate(valid).isValid()).isTrue();

        csvSource.setFile(tempDir.resolve("missing.csv").toString());
        assertThat(service.validate(valid).isValid()).isFalse();
        assertThatThrownBy(() -> service.savePlan(valid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("文件不存在");
    }

    @Test
    void shouldParseAllSourcesBeforeGraphRebuild(@TempDir Path tempDir) throws Exception {
        Path malformed = tempDir.resolve("malformed.geojson");
        Files.writeString(malformed, "{\"type\":\"FeatureCollection\",\"features\":[");
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("malformed", "geojson", malformed, null, null)));
        service.savePlan(plan);

        RoutingProfileManagerStatus.setReady(true);
        try {
            assertThatThrownBy(service::startBuild)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("建图前来源解析失败")
                    .hasMessageContaining("malformed");
        } finally {
            RoutingProfileManagerStatus.setReady(false);
            RoutingProfileManagerStatus.setFailed(false);
            RoutingProfileManagerStatus.setShutdown(false);
        }

        assertThat(service.getPlan().getSources()).hasSize(1);
        assertThat(service.getPlan().getStatus().getState()).isEqualTo("IDLE");
    }

    @Test
    void shouldRejectSourceWithoutLineGeometryBeforeGraphRebuild(@TempDir Path tempDir) throws Exception {
        Path pointOnly = tempDir.resolve("point-only.geojson");
        Files.writeString(pointOnly, """
                {"type":"Feature",
                 "properties":{},
                 "geometry":{"type":"Point","coordinates":[120.1,23.1]}}
                """);
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("point-only", "geojson", pointOnly, null, null)));
        service.savePlan(plan);

        assertThatThrownBy(() -> service.validateSourceContents(plan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有可导入的线状道路几何");
    }

    @Test
    void shouldValidateNativeOsmWithoutMaterializingWholeSource(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("region.osm");
        Files.writeString(osm, """
                <?xml version="1.0" encoding="UTF-8"?>
                <osm version="0.6" generator="test">
                  <node id="1" lat="23.1" lon="120.1"/>
                  <node id="2" lat="23.2" lon="120.2"/>
                  <way id="10">
                    <nd ref="1"/>
                    <nd ref="2"/>
                    <tag k="highway" v="primary"/>
                  </way>
                </osm>
                """);
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("native-osm", "osm", osm, null, null)));

        assertThatCode(() -> service.validateSourceContents(plan))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldRejectUnreadableNativeOsmBeforeGraphRebuild(@TempDir Path tempDir) throws Exception {
        Path pbf = tempDir.resolve("broken.osm.pbf");
        Files.write(pbf, new byte[]{1, 2, 3});
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("broken-osm", "osm", pbf, null, null)));

        assertThatThrownBy(() -> service.validateSourceContents(plan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("建图前来源解析失败")
                .hasMessageContaining("broken.osm.pbf");
    }

    @Test
    void shouldApplyOverlayMatchingSettingsToEngineConfiguration(@TempDir Path tempDir) throws Exception {
        Path roads = tempDir.resolve("restrictions.geojson");
        Files.writeString(roads, """
                {"type":"FeatureCollection","features":[]}
                """);
        EngineProperties engineProperties = engineProperties();
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildDataSourceProperties source = source(
                "overlay", "geojson", roads, null, null);
        source.setMode("overlay");
        source.setMatchTolerance(20d);
        source.setMatchStrategy("stable_id_then_geometry");
        source.setStableIdColumn("road_id");
        source.setMinMatchCoverage(0.85d);
        source.setOnUnmatched("error");
        source.setOnAmbiguous("best");
        source.setMissingValuePolicy("keep");
        source.setOverlayTags(List.of("maxheight", "maxweight"));
        source.setDelimiter(";");
        source.setCharset("GB18030");
        source.setFromNodeColumn("from");
        source.setToNodeColumn("to");
        source.setGeometryColumn("shape");
        source.setNodeIdColumn("node");
        source.setLongitudeColumn("x");
        source.setLatitudeColumn("y");

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source));
        service.savePlan(plan);
        service.applySavedPlanAtStartup();

        CustomRoadSourceProperties applied = engineProperties.getProfiles()
                .get("driving-car").getBuild().getCustomRoads().getSources().get(0);
        assertThat(applied.getMatchStrategy()).isEqualTo("stable_id_then_geometry");
        assertThat(applied.getStableIdColumn()).isEqualTo("road_id");
        assertThat(applied.getMinMatchCoverage()).isEqualTo(0.85d);
        assertThat(applied.getOnUnmatched()).isEqualTo("error");
        assertThat(applied.getOnAmbiguous()).isEqualTo("best");
        assertThat(applied.getOverlayTags()).containsExactly("maxheight", "maxweight");
        assertThat(applied.getDelimiter()).isEqualTo(";");
        assertThat(applied.getCharset()).isEqualTo("GB18030");
        assertThat(applied.getFromNodeColumn()).isEqualTo("from");
        assertThat(applied.getToNodeColumn()).isEqualTo("to");
        assertThat(applied.getGeometryColumn()).isEqualTo("shape");
        assertThat(applied.getNodeIdColumn()).isEqualTo("node");
        assertThat(applied.getLongitudeColumn()).isEqualTo("x");
        assertThat(applied.getLatitudeColumn()).isEqualTo("y");
    }

    @Test
    void shouldApplyAddConflictOverwriteSettingsToEngineConfiguration(@TempDir Path tempDir) throws Exception {
        Path roads = tempDir.resolve("duplicate-roads.geojson");
        Files.writeString(roads, """
                {"type":"FeatureCollection","features":[]}
                """);
        EngineProperties engineProperties = engineProperties();
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildDataSourceProperties source = source(
                "add-conflict", "geojson", roads, null, null);
        source.setMode("add");
        source.setExistingRoadStrategy("overlay");
        source.setMatchTolerance(12d);
        source.setMatchStrategy("stable_id_then_geometry");
        source.setStableIdColumn("road_id");
        source.setMinMatchCoverage(0.75d);
        source.setOnAmbiguous("all");
        source.setMissingValuePolicy("keep");
        source.setOverlayTags(List.of("maxheight", "maxweight"));

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source));
        service.savePlan(plan);
        service.applySavedPlanAtStartup();

        CustomRoadSourceProperties applied = engineProperties.getProfiles()
                .get("driving-car").getBuild().getCustomRoads().getSources().get(0);
        assertThat(applied.getMode()).isEqualTo("add");
        assertThat(applied.getExistingRoadStrategy()).isEqualTo("overlay");
        assertThat(applied.getMatchTolerance()).isEqualTo(12d);
        assertThat(applied.getMatchStrategy()).isEqualTo("stable_id_then_geometry");
        assertThat(applied.getMinMatchCoverage()).isEqualTo(0.75d);
        assertThat(applied.getOverlayTags()).containsExactly("maxheight", "maxweight");
    }

    @Test
    void shouldAllowOsmOverlayMode(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("overlay.osm");
        Files.writeString(osm, """
                <?xml version="1.0" encoding="UTF-8"?>
                <osm version="0.6">
                  <node id="1" lat="23.10" lon="120.10"/>
                  <node id="2" lat="23.20" lon="120.20"/>
                  <way id="10">
                    <nd ref="1"/>
                    <nd ref="2"/>
                    <tag k="highway" v="primary"/>
                    <tag k="maxheight" v="3.5"/>
                  </way>
                </osm>
                """);
        BuildDataSourceProperties osmSource = source("osm-overlay", "osm", osm, null, null);
        osmSource.setMode("overlay");
        osmSource.setMatchTolerance(10d);

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(osmSource));

        EngineProperties engineProperties = engineProperties();
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();
        BuildSourcePlan saved = service.savePlan(plan);

        assertThat(saved.getSources()).hasSize(1);
        assertThat(saved.getSources().get(0).getFormat()).isEqualTo("osm");
        assertThat(saved.getSources().get(0).getMode()).isEqualTo("overlay");

        service.applySavedPlanAtStartup();
        ProfileProperties profile = engineProperties.getProfiles().get("driving-car");
        assertThat(profile.getBuild().getSourceFile()).isNull();
        assertThat(profile.getBuild().getCustomRoads().getSources()).hasSize(1);
    }

    @Test
    void shouldPreviewAllAddOsmSourcesWithoutReadingWholeFiles(@TempDir Path tempDir) throws Exception {
        Path suzhou = tempDir.resolve("suzhou.osm.pbf");
        Path taiwan = tempDir.resolve("taiwan-261027.osm.pbf");
        Files.write(suzhou, new byte[]{1, 2, 3});
        Files.write(taiwan, new byte[]{4, 5, 6});

        EngineProperties engineProperties = engineProperties();
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();
        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(
                source("suzhou", "osm", suzhou, null, null),
                source("taiwan", "osm", taiwan, null, null)));
        service.savePlan(plan);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> previews =
                (List<Map<String, Object>>) service.preview(plan).get("sources");

        assertThat(previews).hasSize(2);
        assertThat(previews)
                .allSatisfy(preview -> assertThat(preview)
                        .containsEntry("nativeOsmImport", true)
                        .containsKey("warning"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> geometrySources = (List<Map<String, Object>>)
                service.previewGeometry(plan.getSources()).get("sources");
        assertThat(geometrySources).hasSize(2);
        assertThat(geometrySources)
                .allSatisfy(source -> assertThat((List<String>) source.get("warnings"))
                        .anyMatch(warning -> warning.contains("暂不执行在线几何预览")));

        service.applySavedPlanAtStartup();
        ProfileProperties profile = engineProperties.getProfiles().get("driving-car");
        assertThat(profile.getBuild().getSourceFile()).isEqualTo(suzhou.toAbsolutePath());
        assertThat(profile.getBuild().getAdditionalSourceFiles())
                .containsExactly(taiwan.toAbsolutePath());
        assertThat(profile.getBuild().getCustomRoads()).isNotNull();
        assertThat(profile.getBuild().getCustomRoads().isReplayStorage()).isFalse();
        assertThat(profile.getBuild().getCustomRoads().getSources()).isEmpty();

        service.completeStartupBuildIfNeeded();
        assertThat(service.getPlan().getSources()).hasSize(2);
        assertThat(service.getPlan().getStatus().getState()).isEqualTo("READY");
        assertThat(service.getPlan().getGraphSourceVersionId())
                .isEqualTo(service.getPlan().getSourceVersionId());
        assertThat(service.getManagedSources()).hasSize(1);
    }

    @Test
    void shouldStoreDraggedUploadInManagedDirectory(@TempDir Path tempDir) {
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();

        MockMultipartFile upload = new MockMultipartFile(
                "files", "dragged-roads.gpkg", "application/octet-stream", new byte[]{1, 2, 3});
        BuildSourceService.BuildUploadResult result =
                service.storeUpload("data", List.of(upload));

        assertThat(result.format()).isEqualTo("geopackage");
        assertThat(result.primaryFile()).contains("build-sources");
        assertThat(Path.of(result.primaryFile())).exists();
        assertThat(result.files()).hasSize(1);
    }

    @Test
    void shouldExposeAndDynamicallyEnableAllConfiguredProfiles(@TempDir Path tempDir) throws Exception {
        Path geopackage = tempDir.resolve("roads.gpkg");
        Path gtfs = tempDir.resolve("transit.zip");
        Files.write(geopackage, new byte[]{1, 2, 3});
        Files.write(gtfs, new byte[]{4, 5, 6});
        EngineProperties engineProperties = engineProperties();
        ProfileProperties publicTransport = profileProperties();
        publicTransport.setEncoderName(EncoderNameEnum.PUBLIC_TRANSPORT);
        publicTransport.getBuild().setGtfsFile(gtfs);
        engineProperties.getProfiles().put("public-transport", publicTransport);
        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();

        List<String> expectedProfiles = List.of(
                "driving-car", "driving-hgv", "driving-military",
                "cycling-regular", "cycling-mountain", "cycling-road", "cycling-electric",
                "foot-walking", "foot-hiking", "wheelchair", "public-transport");
        assertThat(service.getAvailableProfiles()).containsExactlyElementsOf(expectedProfiles);

        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(expectedProfiles);
        plan.setSources(List.of(source("gpkg", "geopackage", geopackage, null, null)));
        BuildSourcePlan saved = service.savePlan(plan);

        assertThat(service.validate(saved).isValid()).isTrue();
        service.applySavedPlanAtStartup();
        assertThat(engineProperties.getProfiles()).containsKeys(
                "cycling-regular", "cycling-mountain", "cycling-road", "cycling-electric",
                "foot-walking", "foot-hiking", "wheelchair", "public-transport");
        assertThat(engineProperties.getProfiles().get("cycling-regular").getEncoderName().encoderName)
                .isEqualTo("cycling-regular");
    }

    @Test
    void shouldDisableProfilesThatAreNoLongerSelected(@TempDir Path tempDir) throws Exception {
        Path geopackage = tempDir.resolve("roads.gpkg");
        Files.write(geopackage, new byte[]{1, 2, 3});
        EngineProperties engineProperties = engineProperties();
        ProfileProperties publicTransport = profileProperties();
        publicTransport.setEncoderName(EncoderNameEnum.PUBLIC_TRANSPORT);
        engineProperties.getProfiles().put("public-transport", publicTransport);

        BuildSourceService service = new BuildSourceService(
                engineProperties, null, tempDir.resolve("build-sources").toString());
        service.initialize();
        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("gpkg", "geopackage", geopackage, null, null)));

        service.savePlan(plan);
        service.applySavedPlanAtStartup();

        assertThat(engineProperties.getInitializedActiveProfiles())
                .containsOnlyKeys("driving-car");
    }

    @Test
    void shouldInferOsmFormatFromPbfExtension(@TempDir Path tempDir) throws Exception {
        Path pbf = tempDir.resolve("suzhou.osm.pbf");
        Files.write(pbf, new byte[]{1, 2, 3});
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();
        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("osm", "geojson", pbf, null, null)));

        BuildSourcePlan saved = service.savePlan(plan);

        assertThat(saved.getSources().get(0).getFormat()).isEqualTo("osm");
    }

    @Test
    void shouldRejectPublicTransportWithoutGtfs(@TempDir Path tempDir) throws Exception {
        Path geopackage = tempDir.resolve("roads.gpkg");
        Files.write(geopackage, new byte[]{1, 2, 3});
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();
        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("public-transport"));
        plan.setSources(List.of(source("gpkg", "geopackage", geopackage, null, null)));

        BuildSourceValidation validation = service.validate(plan);

        assertThat(validation.isValid()).isFalse();
        assertThat(validation.getErrors())
                .extracting(BuildSourceValidation.Issue::message)
                .anyMatch(message -> message.contains("GTFS"));
    }

    @Test
    void shouldRecordBuildRetainSourcesAndDeleteManagedSources(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("region.osm.pbf");
        Files.write(osm, new byte[]{1, 2, 3});
        Path store = tempDir.resolve("build-sources");
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, store.toString());
        service.initialize();
        BuildSourcePlan plan = new BuildSourcePlan();
        plan.setProfiles(List.of("driving-car"));
        plan.setSources(List.of(source("osm", "osm", osm, null, null)));
        BuildSourcePlan saved = service.savePlan(plan);

        saved.getStatus().setState("READY");
        saved.getStatus().setStartedAt("2026-01-01T00:00:00Z");
        saved.getStatus().setFinishedAt("2026-01-01T00:01:00Z");
        service.recordSuccessfulBuild(saved);
        service.recordSuccessfulBuild(saved);

        assertThat(service.getManagedSources()).hasSize(1);
        ManagedBuildDataSource managed = service.getManagedSources().get(0);
        assertThat(managed.getProfiles()).containsExactly("driving-car");
        assertThat(managed.getSources()).hasSize(1);
        assertThat(managed.getSources().get(0).getFormat()).isEqualTo("osm");
        assertThat(service.getPlan().getProfiles()).containsExactly("driving-car");
        assertThat(service.getPlan().getSources()).hasSize(1);
        assertThat(service.getPlan().getStatus().getState()).isEqualTo("READY");
        assertThat(service.getPlan().getStatus().getMessage()).contains("已保留");
        assertThat(service.getPlan().getSourceVersionId()).startsWith("bsv-");
        assertThat(service.getPlan().getGraphSourceVersionId())
                .isEqualTo(service.getPlan().getSourceVersionId());
        assertThat(managed.getSourceVersionId())
                .isEqualTo(service.getPlan().getSourceVersionId());

        BuildSourceService reloaded = new BuildSourceService(
                engineProperties(), null, store.toString());
        reloaded.initialize();
        assertThat(reloaded.getPlan().getSources()).hasSize(1);
        assertThat(reloaded.getManagedSources()).hasSize(1);
        assertThat(reloaded.deleteManagedSource(managed.getId())).isTrue();

        BuildSourceService afterDelete = new BuildSourceService(
                engineProperties(), null, store.toString());
        afterDelete.initialize();
        assertThat(afterDelete.getManagedSources()).isEmpty();
    }

    @Test
    void shouldGenerateStableSourceVersionIdForEquivalentSourceLists(@TempDir Path tempDir) throws Exception {
        Path osm = tempDir.resolve("region.osm.pbf");
        Files.write(osm, new byte[]{1, 2, 3});
        BuildSourceService service = new BuildSourceService(
                engineProperties(), null, tempDir.resolve("build-sources").toString());
        service.initialize();

        BuildSourcePlan first = new BuildSourcePlan();
        first.setProfiles(List.of("driving-car"));
        first.setSources(List.of(source("first-id", "osm", osm, null, null)));
        String firstVersionId = service.savePlan(first).getSourceVersionId();

        BuildSourcePlan equivalent = new BuildSourcePlan();
        equivalent.setProfiles(List.of("driving-car"));
        BuildDataSourceProperties renamed =
                source("second-id", "osm", osm, null, null);
        renamed.setName("renamed-source");
        equivalent.setSources(List.of(renamed));
        BuildSourcePlan savedEquivalent = service.savePlan(equivalent);

        assertThat(firstVersionId).startsWith("bsv-");
        assertThat(savedEquivalent.getSourceVersionId()).isEqualTo(firstVersionId);

        Files.write(osm, new byte[]{1, 2, 3, 4});
        BuildSourcePlan changedContent = new BuildSourcePlan();
        changedContent.setProfiles(List.of("driving-car"));
        changedContent.setSources(List.of(source("third-id", "osm", osm, null, null)));
        assertThat(service.savePlan(changedContent).getSourceVersionId())
                .isNotEqualTo(firstVersionId);
    }

    private EngineProperties engineProperties() {
        EngineProperties properties = new EngineProperties();
        profileProperties().setEnabled(true);
        ProfileProperties defaultProfile = properties.getProfileDefault();
        defaultProfile.setEnabled(false);
        properties.getProfiles().put("driving-car", profileProperties());
        properties.getProfiles().get("driving-car").setEnabled(true);
        return properties;
    }

    private ProfileProperties profileProperties() {
        ProfileProperties profile = new ProfileProperties();
        profile.setEnabled(true);
        return profile;
    }

    private BuildDataSourceProperties source(String id, String format, Path file,
                                             Path nodes, Path restrictions) {
        BuildDataSourceProperties source = new BuildDataSourceProperties();
        source.setId(id);
        source.setName(id);
        source.setFormat(format);
        source.setFile(file.toString());
        if (nodes != null) {
            source.setNodesFile(nodes.toString());
        }
        if (restrictions != null) {
            source.setTurnRestrictionsFile(restrictions.toString());
        }
        return source;
    }
}
