package org.heigit.geovisroute.routing.graphhopper.extensions;

import org.geotools.geopkg.GeoPackage;
import org.geotools.geopkg.geom.GeoPkgGeomWriter;
import org.heigit.geovisroute.config.profile.CustomRoadNetworkProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoadSourceAdaptersTest {

    @Test
    void shouldExposeOneSymmetricalAdapterPerSupportedFormat() {
        List<RoadSourceAdapter> adapters = List.of(
                new OsmRoadSourceAdapter(),
                new ShapefileRoadSourceAdapter(),
                new GeoJsonRoadSourceAdapter(),
                new GeoPackageRoadSourceAdapter(),
                new CsvRoadSourceAdapter());

        assertThat(adapters)
                .extracting(RoadSourceAdapter::format)
                .containsExactlyInAnyOrder(
                        RoadSourceFormat.OSM,
                        RoadSourceFormat.SHAPEFILE,
                        RoadSourceFormat.GEOJSON,
                        RoadSourceFormat.GEOPACKAGE,
                        RoadSourceFormat.CSV);
    }

    @Test
    void shouldReadCsvWithExplicitNodesAndRoadAttributes(@TempDir Path tempDir) throws Exception {
        Path nodes = tempDir.resolve("nodes.csv");
        Files.writeString(nodes, """
                node_id,lon,lat
                A,120.1,23.1
                B,120.2,23.2
                """);
        Path edges = tempDir.resolve("edges.csv");
        Files.writeString(edges, """
                from_node_id,to_node_id,wkt,road_type,direction,speed_kph,access,street_name
                A,B,"LINESTRING (120.1 23.1, 120.15 23.15, 120.2 23.2)",primary,forward,40,true,Main Road
                """);

        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setFile(edges.toString());
        config.setNodesFile("nodes.csv");
        config.setRoadClassColumn("road_type");
        config.setDirectionColumn("direction");
        config.setSpeedColumn("speed_kph");
        config.setAccessColumn("access");
        config.setNameColumn("street_name");

        List<RoadFeature> features = new CsvRoadSourceAdapter()
                .read(edges, config)
                .features();

        assertThat(features).hasSize(1);
        RoadFeature feature = features.get(0);
        assertThat(feature.getFromNodeId()).isEqualTo("A");
        assertThat(feature.getToNodeId()).isEqualTo("B");
        assertThat(feature.getFromCoordinate()).containsExactly(23.1, 120.1);
        assertThat(feature.getToCoordinate()).containsExactly(23.2, 120.2);
        assertThat(feature.getTags())
                .containsEntry("highway", "primary")
                .containsEntry("oneway", "yes")
                .containsEntry("maxspeed", "40")
                .containsEntry("access", "yes")
                .containsEntry("name", "Main Road");
        assertThat(feature.getLines()).hasSize(1);
        assertThat(feature.getLines().get(0)).hasSize(3);
    }

    @Test
    void shouldApplyPropertyMappingToGeoJson() {
        String geoJson = """
                {
                  "type": "Feature",
                  "properties": {
                    "road_type": "residential",
                    "direction": "both",
                    "from": "N1",
                    "to": "N2"
                  },
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.1, 23.1], [120.2, 23.2]]
                  }
                }
                """;
        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setPropertyMapping(Map.of("road_type", "highway"));
        config.setFromNodeColumn("from");
        config.setToNodeColumn("to");
        config.setDirectionColumn("direction");

        List<RoadFeature> features = new GeoJsonRoadSourceAdapter()
                .readGeoJson(geoJson, config);

        assertThat(features).hasSize(1);
        assertThat(features.get(0).getTags())
                .containsEntry("highway", "residential")
                .containsEntry("oneway", "no");
        assertThat(features.get(0).getFromNodeId()).isEqualTo("N1");
        assertThat(features.get(0).getToNodeId()).isEqualTo("N2");
    }

    @Test
    void shouldKeepRootLineStringGeometry() {
        String geoJson = """
                {
                  "type": "LineString",
                  "coordinates": [[120.1, 23.1], [120.2, 23.2]]
                }
                """;

        List<RoadFeature> features = new GeoJsonRoadSourceAdapter().readGeoJson(geoJson);

        assertThat(features).hasSize(1);
        assertThat(features.get(0).getLines()).hasSize(1);
        assertThat(features.get(0).getLines().get(0)).hasSize(2);
    }

    @Test
    void shouldReadGeoPackageLayerAndProperties(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("roads.gpkg");
        try (GeoPackage geopackage = new GeoPackage(file.toFile())) {
            geopackage.init();
            LineString line = new GeometryFactory().createLineString(new Coordinate[]{
                    new Coordinate(120.1, 23.1),
                    new Coordinate(120.15, 23.15),
                    new Coordinate(120.2, 23.2)});
            try (Connection connection = geopackage.getDataSource().getConnection()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("""
                            CREATE TABLE roads (
                              fid INTEGER PRIMARY KEY AUTOINCREMENT,
                              geom BLOB NOT NULL,
                              from_node_id TEXT,
                              to_node_id TEXT,
                              road_type TEXT,
                              speed_kph INTEGER
                            )
                            """);
                    statement.execute("""
                            INSERT INTO gpkg_contents
                              (table_name, data_type, identifier, description, last_change,
                               min_x, min_y, max_x, max_y, srs_id)
                            VALUES
                              ('roads', 'features', 'roads', '', '2026-11-25T00:00:00.000Z',
                               120.1, 23.1, 120.2, 23.2, 4326)
                            """);
                    statement.execute("""
                            INSERT INTO gpkg_geometry_columns
                              (table_name, column_name, geometry_type_name, srs_id, z, m)
                            VALUES
                              ('roads', 'geom', 'LINESTRING', 4326, 0, 0)
                            """);
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO roads
                          (geom, from_node_id, to_node_id, road_type, speed_kph)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
                    statement.setBytes(1, new GeoPkgGeomWriter().write(line));
                    statement.setString(2, "A");
                    statement.setString(3, "B");
                    statement.setString(4, "primary");
                    statement.setInt(5, 40);
                    statement.executeUpdate();
                }
            }
        }

        CustomRoadNetworkProperties config = new CustomRoadNetworkProperties();
        config.setFile(file.toString());
        config.setLayer("roads");
        config.setRoadClassColumn("road_type");
        config.setSpeedColumn("speed_kph");

        List<RoadFeature> features = new GeoPackageRoadSourceAdapter()
                .read(file, config)
                .features();

        assertThat(features).hasSize(1);
        assertThat(features.get(0).getTags())
                .containsEntry("highway", "primary")
                .containsEntry("maxspeed", "40");
        assertThat(features.get(0).getFromNodeId()).isEqualTo("A");
        assertThat(features.get(0).getLines().get(0)).hasSize(3);
    }

    @Test
    void shouldMapBikeFootWheelchairAndSurfaceAttributes() {
        String geoJson = """
                {
                  "type": "Feature",
                  "properties": {
                    "road_class": "cycleway",
                    "bicycle_access": "designated",
                    "foot_access": "yes",
                    "wheelchair_access": "limited",
                    "surface_type": "Asphalt",
                    "smoothness_type": "good",
                    "track_type": "grade1",
                    "sac_scale": "hiking",
                    "bike_direction": "both",
                    "foot_direction": "forward",
                    "gradient": "5%",
                    "width_m": "2.5",
                    "curb": "lowered"
                  },
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[120.1, 23.1], [120.2, 23.2]]
                  }
                }
                """;

        List<RoadFeature> features = new GeoJsonRoadSourceAdapter().readGeoJson(geoJson);

        assertThat(features).hasSize(1);
        assertThat(features.get(0).getTags())
                .containsEntry("highway", "cycleway")
                .containsEntry("bicycle", "designated")
                .containsEntry("foot", "yes")
                .containsEntry("wheelchair", "limited")
                .containsEntry("surface", "asphalt")
                .containsEntry("smoothness", "good")
                .containsEntry("tracktype", "grade1")
                .containsEntry("sac_scale", "hiking")
                .containsEntry("oneway:bicycle", "no")
                .containsEntry("oneway:foot", "yes")
                .containsEntry("incline", "5%")
                .containsEntry("width", "2.5")
                .containsEntry("kerb", "lowered");
    }
}
