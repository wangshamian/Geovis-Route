# 建图数据源管理

建图数据源管理页用于配置完整建图计划：

```text
http://localhost:8082/gr/road-network-manager.html
```

进入页面的「建图数据源」页签后，可以选择目标 Profile，并组合使用：

- OSM：`.osm.pbf`、`.osm`、`.osm.gz`、`.osm.zip`
- GeoPackage：`.gpkg`
- Shapefile：`.shp` 及同名附属文件
- GeoJSON：`.geojson`、`.json`
- CSV：边表、节点表和转向限制 CSV

所有启用来源地位相同，会按页面中的顺序依次导入同一张图。可以组合多个 OSM，也可以混合 OSM、Shapefile、GeoJSON、GeoPackage 和 CSV；不再限制 OSM 数量。

多个 OSM 采用追加导入，并为后续 OSM 分配独立节点编号，不会覆盖前一个 OSM 的图数据。由于当前没有跨 OSM 文件的全局 OSM 节点 ID 去重，重叠区域可能产生重复边；需要拼接区域时，应尽量使用互不重叠的裁剪范围。

Profile 选择区包含 `gr-config.yml` 中全部 Profile，包括被注释掉的 Profile：

| Profile | 中文名称 |
| --- | --- |
| `driving-car` | 驾车 |
| `driving-hgv` | 重型货车 |
| `driving-military` | 军车 |
| `cycling-regular` | 普通骑行 |
| `cycling-mountain` | 山地骑行 |
| `cycling-road` | 公路骑行 |
| `cycling-electric` | 电动自行车 |
| `foot-walking` | 步行 |
| `foot-hiking` | 徒步 |
| `wheelchair` | 轮椅 |
| `public-transport` | 公共交通 |

未在运行配置中启用的 Profile 会在建图时按 `profile_default` 动态启用。`public-transport` 需要先配置有效的 `build.gtfs_file`，否则校验会直接阻止建图。

所有数据源路径都必须是运行 API 的主机可访问路径。页面把路径和建图参数保存到服务端，不会把大型文件复制进浏览器内存。
数据源格式会根据文件扩展名自动纠正，例如 `.osm.pbf` 会按 OSM 建图，而不是按 GeoJSON 解析。

页面支持把单个文件或整个目录拖到数据源卡片中。上传文件会保存到：

```text
./build-sources/uploads/<uuid>/
```

Shapefile 可以一次拖入 `.shp/.dbf/.shx/.prj/.cpg`；CSV 可以分别拖入边表、节点表和转向限制表。

页面包含「建图数据源」和「数据源管理」两个标签。每次建图成功后，本次使用的 Profile 和启用来源会作为一条记录加入数据源管理。删除记录只移除管理条目，不会删除原始文件、上传文件或当前路由图。

## 配置存储

计划默认保存在：

```text
./build-sources/plan.json
```

可以通过以下配置修改目录：

```yaml
ors:
  engine:
    build_source_store_dir: ./build-sources
```

保存后的计划会在下一次服务启动前自动应用到 `EngineProperties`。通过页面点击「开始建图」则会：

1. 对目标 Profile 按顺序应用全部启用的 OSM 与外部矢量数据源。
2. 获取全局图更新写锁。
3. 关闭当前路由图并重新构建。
4. 重建位置索引和 CH/Core 等预处理。
5. 完成后恢复路由服务。

每次开始建图都会强制重新导入全部启用来源，不会复用上一次生成的旧图。

建图期间 `/directions`、`/matrix`、`/isochrones`、`/snap` 等图相关接口返回 `503`。

## API

### 获取当前计划

```http
GET /gr/build-sources
```

响应包含 `plan`、可用 `profiles`、`validation` 和构建 `status`。

### 保存计划

```http
PUT /gr/build-sources
Content-Type: application/json
```

示例：

```json
{
  "profiles": ["driving-car", "driving-hgv"],
  "sources": [
    {
      "id": "osm",
      "name": "taiwan.osm.pbf",
      "format": "osm",
      "file": "/data/taiwan.osm.pbf",
      "enabled": true
    },
    {
      "id": "gpkg",
      "name": "city-roads.gpkg",
      "format": "geopackage",
      "file": "/data/city-roads.gpkg",
      "layer": "roads",
      "enabled": true,
      "mode": "add",
      "snap_radius": 25,
      "endpoint_snap_tolerance": 1,
      "intersection_tolerance": 1
    }
  ]
}
```

CSV 来源可以附加：

```json
{
  "format": "csv",
  "file": "/data/edges.csv",
  "nodes_file": "/data/nodes.csv",
  "turn_restrictions_file": "/data/turn-restrictions.csv"
}
```

### 覆盖已有道路属性

非 OSM 来源可以设置 `"mode": "overlay"`，只更新匹配到的已有道路，不新增边。推荐同时显式配置匹配策略和覆盖字段：

```json
{
  "format": "geojson",
  "file": "/data/bridge-restrictions.geojson",
  "mode": "overlay",
  "overlay_tags": ["maxheight", "maxweight"],
  "property_mapping": {
    "限高": "maxheight",
    "限重": "maxweight"
  },
  "match_strategy": "stable_id_then_geometry",
  "stable_id_column": "road_id",
  "match_tolerance": 20,
  "min_match_coverage": 0.8,
  "on_unmatched": "warn",
  "on_ambiguous": "all",
  "missing_value_policy": "keep"
}
```

| 字段 | 取值 | 说明 |
| --- | --- | --- |
| `match_strategy` | `geometry`、`stable_id_then_geometry` | 仅几何匹配，或先按稳定道路 ID 匹配、未命中再回退几何 |
| `stable_id_column` | 字符串 | 稳定 ID 所在列；未填写时尝试 `road_id`、`osm_id`、`feature_id` 等常见列 |
| `min_match_coverage` | `0` 到 `1` | 几何采样的最低命中比例；空值或 `0` 保持旧版宽松行为 |
| `on_unmatched` | `warn`、`error` | 未匹配要素是警告跳过还是阻止建图 |
| `on_ambiguous` | `all`、`best`、`error` | 一个要素匹配多条边时全部覆盖、只取最优边或阻止建图 |
| `missing_value_policy` | `keep`、`clear` | 覆盖字段缺失时保留原值或显式清零 |

`clear` 会实际清除匹配边上的对应限制值，应仅在来源数据经过完整校验时使用。OSM 来源由原生解析器导入，不支持 `overlay`。

### 校验计划

```http
POST /gr/build-sources/validate
```

只校验文件、格式、Profile 和附属文件，不修改当前图。

### 预检匹配结果

```http
POST /gr/build-sources/preview
Content-Type: application/json
```

请求体与保存计划相同。响应包含静态文件统计和每个 Profile 的 overlay 匹配结果：

- 匹配要素数、匹配边数
- 未匹配和多匹配要素数
- 当前 Profile 是否具备可覆盖的限制存储

预检基于当前已加载图，不包含同一建图计划中尚未导入的 OSM 或新增道路。正式建图时仍会按计划顺序重新匹配。

### 开始建图

```http
POST /gr/build-sources/build
```

接口返回 `202 Accepted`，客户端通过 `GET /gr/build-sources` 轮询 `status.state`：

- `IDLE`
- `BUILDING`
- `READY`
- `FAILED`

### 上传数据文件

```http
POST /gr/build-sources/upload
Content-Type: multipart/form-data
```

参数：

- `role`：`data`、`nodes` 或 `turn_restrictions`
- `files`：一个或多个文件

响应中的 `primaryFile`、`nodesFile`、`turnRestrictionsFile` 可以直接写回建图计划。默认单文件上限为 20 GB，可通过 `spring.servlet.multipart.max-file-size` 调整。

### 获取数据源管理记录

```http
GET /gr/build-sources/managed
```

返回成功建图后自动生成的数据源快照。

### 删除数据源管理记录

```http
DELETE /gr/build-sources/managed/{id}
```

仅删除管理记录，不删除原始数据文件，也不重建或删除当前路由图。
