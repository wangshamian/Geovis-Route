package com.graphhopper.offroad;

import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.gce.geotiff.GeoTiffReader;

import java.awt.image.Raster;
import java.io.IOException;
import java.nio.file.Path;

/**
 * 单波段 Float32 GeoTIFF 图层。
 */
public final class GeoTiffLayer implements AutoCloseable {
    private final Path file;
    private final GeoTiffReader reader;
    private final GridCoverage2D coverage;
    private final Raster raster;
    private final double minX;
    private final double minY;
    private final double spanX;
    private final double spanY;
    private final double scale;
    private final double offset;
    private final double verticalOffset;
    private final Double noData;

    public GeoTiffLayer(Path file, double scale, double offset,
                        double verticalOffset, Double noData) throws IOException {
        this.file = file;
        try {
            this.reader = new GeoTiffReader(file.toFile());
            this.coverage = reader.read(null);
        } catch (Exception e) {
            throw new IOException("无法读取 GeoTIFF：" + file + "：" + e.getMessage(), e);
        }
        if (coverage == null) {
            throw new IOException("GeoTIFF 无可用 coverage：" + file);
        }
        this.raster = coverage.getRenderedImage().getData();
        double[] bounds = bounds(coverage);
        this.minX = bounds[0];
        this.minY = bounds[1];
        this.spanX = bounds[2];
        this.spanY = bounds[3];
        this.scale = scale;
        this.offset = offset;
        this.verticalOffset = verticalOffset;
        this.noData = noData;
    }

    public Double sample(double lat, double lon) {
        double maxX = minX + spanX;
        double maxY = minY + spanY;
        if (lon < minX || lon > maxX || lat < minY || lat > maxY) {
            return null;
        }
        int width = raster.getWidth();
        int height = raster.getHeight();
        int x = (int) Math.floor((lon - minX) / spanX * width);
        int y = (int) Math.floor((maxY - lat) / spanY * height);
        x = Math.max(0, Math.min(width - 1, x));
        y = Math.max(0, Math.min(height - 1, y));
        double value = raster.getSampleDouble(x, y, 0);
        if (!Double.isFinite(value) || noData != null && Math.abs(value - noData) < 1e-6) {
            return null;
        }
        return value * scale + offset + verticalOffset;
    }

    public boolean hasSameGrid(GeoTiffLayer other) {
        return raster.getWidth() == other.raster.getWidth()
                && raster.getHeight() == other.raster.getHeight()
                && Math.abs(minX - other.minX) < 1e-10
                && Math.abs(minY - other.minY) < 1e-10
                && Math.abs(spanX - other.spanX) < 1e-10
                && Math.abs(spanY - other.spanY) < 1e-10;
    }

    public Path getFile() {
        return file;
    }

    @Override
    public void close() {
        coverage.dispose(true);
        reader.dispose();
    }

    private double[] bounds(GridCoverage2D gridCoverage) throws IOException {
        try {
            Object envelope = gridCoverage.getClass().getMethod("getEnvelope2D").invoke(gridCoverage);
            return new double[]{
                    ((Number) envelope.getClass().getMethod("getMinX").invoke(envelope)).doubleValue(),
                    ((Number) envelope.getClass().getMethod("getMinY").invoke(envelope)).doubleValue(),
                    ((Number) envelope.getClass().getMethod("getWidth").invoke(envelope)).doubleValue(),
                    ((Number) envelope.getClass().getMethod("getHeight").invoke(envelope)).doubleValue()
            };
        } catch (ReflectiveOperationException e) {
            throw new IOException("无法读取 GeoTIFF 地理范围：" + file, e);
        }
    }
}
