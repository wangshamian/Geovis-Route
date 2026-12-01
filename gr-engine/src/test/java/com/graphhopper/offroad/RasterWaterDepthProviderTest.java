package com.graphhopper.offroad;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class RasterWaterDepthProviderTest {

    @Test
    void shouldReadDepthScaleAndTreatZeroAsNoData(@TempDir Path tempDir) throws Exception {
        Path imageFile = tempDir.resolve("depth.png");
        Path metaFile = tempDir.resolve("depth.json");

        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setSample(0, 0, 0, 10);
        image.getRaster().setSample(1, 0, 0, 20);
        image.getRaster().setSample(0, 1, 0, 30);
        image.getRaster().setSample(1, 1, 0, 0);
        ImageIO.write(image, "png", imageFile.toFile());
        Files.writeString(metaFile, """
                {
                  "bbox": [120.0, 22.0, 121.0, 23.0],
                  "depth_scale": 0.5,
                  "nodata_value": 0,
                  "source": "test bathymetry",
                  "vertical_datum": "mean sea level",
                  "resolution_m": 500
                }
                """);

        RasterWaterDepthProvider provider = new RasterWaterDepthProvider(imageFile, metaFile);

        assertThat(provider.getWaterDepth(22.75, 120.25)).isEqualTo(5.0);
        assertThat(provider.getWaterDepth(22.25, 120.25)).isEqualTo(15.0);
        assertThat(provider.getWaterDepth(22.25, 120.75)).isNull();
        assertThat(provider.getWaterDepth(21.0, 120.25)).isNull();
        assertThat(provider.getSource()).isEqualTo("test bathymetry");
        assertThat(provider.getResolutionMeters()).isEqualTo(500);
    }

    @Test
    void shouldReadBundledSixteenBitGebcoRaster() throws Exception {
        Path root = Files.exists(Path.of("bathymetry")) ? Path.of("") : Path.of("..");
        Path imageFile = root.resolve("bathymetry/gebco-taiwan.png");
        Path metaFile = root.resolve("bathymetry/gebco-taiwan.json");

        RasterWaterDepthProvider provider = new RasterWaterDepthProvider(imageFile, metaFile);

        assertThat(provider.getWaterDepth(24.5, 122.0)).isGreaterThan(10);
        assertThat(provider.getWaterDepth(25.05, 121.50)).isNull();
    }
}
