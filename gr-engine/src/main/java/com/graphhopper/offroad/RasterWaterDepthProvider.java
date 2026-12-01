package com.graphhopper.offroad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

/**
 * 基于离线栅格的水深提供者。
 * <p>
 * 栅格像元值通过 {@code depth = raw * depth_scale + depth_offset} 换算为米，
 * 0 或小于 0 的像元视为非水域。元数据格式与 WorldCover 类似，使用 bbox、宽高和水深换算参数。
 */
public class RasterWaterDepthProvider implements WaterDepthProvider {

    private final BufferedImage image;
    private final int width;
    private final int height;
    private final double minLon;
    private final double minLat;
    private final double maxLon;
    private final double maxLat;
    private final double depthScale;
    private final double depthOffset;
    private final int noDataValue;
    private final String source;
    private final String verticalDatum;
    private final String attribution;
    private final String note;
    private final Double resolutionMeters;

    public RasterWaterDepthProvider(Path imageFile, Path metaFile) throws IOException {
        this.image = ImageIO.read(imageFile.toFile());
        if (image == null) {
            throw new IOException("无法解析水深栅格：" + imageFile);
        }
        this.width = image.getWidth();
        this.height = image.getHeight();

        JsonNode meta = new ObjectMapper().readTree(metaFile.toFile());
        JsonNode bbox = meta.path("bbox");
        if (!bbox.isArray() || bbox.size() < 4) {
            throw new IOException("水深元数据缺少 bbox：" + metaFile);
        }
        this.minLon = bbox.get(0).asDouble();
        this.minLat = bbox.get(1).asDouble();
        this.maxLon = bbox.get(2).asDouble();
        this.maxLat = bbox.get(3).asDouble();
        if (maxLon <= minLon || maxLat <= minLat) {
            throw new IOException("水深元数据 bbox 无效：" + metaFile);
        }

        this.depthScale = meta.path("depth_scale").asDouble(1.0);
        this.depthOffset = meta.path("depth_offset").asDouble(0.0);
        this.noDataValue = meta.path("nodata_value").asInt(0);
        this.source = textValue(meta, "source");
        this.verticalDatum = textValue(meta, "vertical_datum");
        this.attribution = textValue(meta, "attribution");
        this.note = textValue(meta, "note");
        this.resolutionMeters = meta.hasNonNull("resolution_m")
                ? meta.path("resolution_m").asDouble()
                : null;
    }

    private static String textValue(JsonNode meta, String field) {
        JsonNode value = meta.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    @Override
    public Double getWaterDepth(double lat, double lon) {
        if (lon < minLon || lon > maxLon || lat < minLat || lat > maxLat || width <= 0 || height <= 0) {
            return null;
        }
        int x = (int) ((lon - minLon) / (maxLon - minLon) * width);
        int y = (int) ((maxLat - lat) / (maxLat - minLat) * height);
        x = Math.max(0, Math.min(width - 1, x));
        y = Math.max(0, Math.min(height - 1, y));
        if (image.getColorModel().hasAlpha()
                && image.getRaster().getSample(x, y, image.getRaster().getNumBands() - 1) == 0) {
            return null;
        }
        int raw = image.getRaster().getSample(x, y, 0);
        if (raw == noDataValue) {
            return null;
        }
        double depth = raw * depthScale + depthOffset;
        return depth > 0 ? depth : null;
    }

    @Override
    public String getSource() {
        return source;
    }

    @Override
    public String getVerticalDatum() {
        return verticalDatum;
    }

    @Override
    public String getAttribution() {
        return attribution;
    }

    @Override
    public String getNote() {
        return note;
    }

    @Override
    public Double getResolutionMeters() {
        return resolutionMeters;
    }
}
