# 台湾周边水深栅格

- 数据源：GEBCO 2026 Grid，15 角秒网格。
- 裁剪范围：经度 118.15~122.10，纬度 21.80~26.40。
- 文件：`gebco-taiwan.png` 为 16 位灰度栅格，像元值乘以 `0.1` 得到水深（米）；`0` 表示非水域或无数据。
- 引用：GEBCO Compilation Group (2026) GEBCO 2026 Grid, doi:10.5285/4f68d5c7-45eb-f999-e063-7086abc036fa。
- 用途：近海与近岸水深态势判读，不用于航海安全，也不代表实时河流、水库或涉水点深度。

如需更新数据，可从 GEBCO 下载 ESRI ASCII 子集，再运行：

```bash
python scripts/build_water_depth_raster.py \
  <gebco_subset.asc> bathymetry/gebco-taiwan.png bathymetry/gebco-taiwan.json
```
