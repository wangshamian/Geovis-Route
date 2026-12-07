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

所有启用来源会导入同一张图。原生 OSM/PBF 先按页面中的顺序流式追加，随后按页面中的顺序处理 Shapefile、GeoJSON、GeoPackage 和 CSV；可以混合多种来源，不再限制 OSM 数量。

多个 OSM 均由 GraphHopper 原生流式读取并追加到同一张图，单个文件不会在预检或建图前被整体展开到 Java 堆中。每个 OSM 文件独立解析节点并映射到新的内部节点编号，不会覆盖前一个 OSM 的图数据。由于当前没有跨 OSM 文件的全局 OSM 节点 ID 去重，重叠区域可能产生重复边；需要拼接区域时，应尽量使用互不重叠的裁剪范围。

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

页面包含「建图数据源」和「数据源管理」两个区域。每次建图成功后，完整 Profile 和来源清单会保留为当前计划，同时作为一条历史记录加入数据源管理。历史批次提供「继承此批」，顶部提供「继承上一批」和「合并新来源」；继承时会按文件、附属文件、格式、图层和模式去重。单个来源可以从当前完整清单中移除。删除历史记录只移除管理条目，不会删除原始文件、上传文件或当前路由图。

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

是否在 `java -jar` 启动时应用保存的计划并初始化路由图，由以下字段控制：

```yaml
ors:
  engine:
    # true：启动时应用 plan.json 并初始化/建图
    # false：先启动管理服务，等待本页面触发首次建图
    build_on_startup: false
```

设为 `true` 时，保存后的计划会在下一次服务启动前自动应用到 `EngineProperties`。设为 `false` 时，启动阶段不会应用 `plan.json`，也不会初始化路由图；页面和建图管理 API 仍可访问，点击「开始建图」后才会加载保存的来源并完成首次建图。此时在首次建图完成前，`/health` 保持 `503 not ready`。

通过页面点击「开始建图」则会：

1. 对目标 Profile 按顺序追加全部启用的 OSM/PBF，再应用外部矢量数据源。
2. 获取全局图更新写锁。
3. 关闭当前路由图并重新构建。
4. 重建位置索引和 CH/Core 等预处理。
5. 完成后恢复路由服务并保留当前完整来源清单。

每次开始建图都会强制重新导入全部启用来源，不会复用上一次生成的旧图。
开始前会再次校验保存的完整来源清单，包括文件、格式、Profile、附属文件和来源配置。
通过页面或 API 触发建图时，外部矢量来源会被完整解析，确认至少包含线状道路几何且坐标合法。所有 `add` 模式的 OSM/PBF 都由 GraphHopper 原生流式导入，开始前只逐个探测文件头和首批元素，避免大型 PBF 在预检阶段展开为线段对象；后续解析失败会通过 `FAILED` 状态返回。任一前置校验失败时不会进入 `BUILDING`，也不会关闭或替换当前路由图。

计划中的 `source_version_id` 是完整来源清单与文件大小、修改时间的内容指纹。成功建图后，`graph_source_version_id` 记录当前路由图实际使用的来源版本。历史记录也会保存对应的 `source_version_id`。

建图期间 `/directions`、`/matrix`、`/isochrones`、`/snap` 等图相关接口返回 `503`。

## API

### 获取当前计划

```http
GET /gr/build-sources
```

响应包含 `plan`、可用 `profiles`、`validation`、构建 `status`、`buildOnStartup` 和 `engineReady`。`plan.source_version_id` 表示当前完整清单版本，`plan.graph_source_version_id` 表示当前路由图已经成功使用的来源版本。关闭启动建图且尚未手动建图时，`engineReady` 为 `false`，即使磁盘中的上次构建状态为 `READY`，接口也会返回等待手动建图的 `IDLE` 状态。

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
  "match_strategy": "geometry",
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

`clear` 会实际清除匹配边上的对应限制值，应仅在来源数据经过完整校验时使用。

### 新增道路时覆盖重复道路

`add` 模式默认始终创建新边。如果来源可能包含与原始道路相同的稳定 ID 或几何，可以设置 `existing_road_strategy=overlay`：

```json
{
  "format": "geojson",
  "file": "/data/road-updates.geojson",
  "mode": "add",
  "existing_road_strategy": "overlay",
  "overlay_tags": ["maxheight", "maxwidth", "maxweight"],
  "match_strategy": "geometry",
  "match_tolerance": 20,
  "min_match_coverage": 0.8,
  "on_ambiguous": "all",
  "missing_value_policy": "keep"
}
```

处理规则：

1. `match_strategy=geometry` 时按几何和覆盖率匹配已有道路。
2. `match_strategy=stable_id_then_geometry` 时先按稳定 ID 匹配，未命中后再回退到几何匹配。
3. 命中后只覆盖 `overlay_tags` 中的字段，不创建平行边。
4. 完全未命中时按普通新增道路处理。

`append` 保持原有行为并新增平行边；`overlay` 用于“存在则更新、不存在则新增”。OSM 来源使用该策略时也会进入统一路网解析流程，而不是 GraphHopper 原生流式导入。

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

请求体与保存计划相同。响应包含 `sourceVersionId`、静态文件统计和每个 Profile 的 overlay 匹配结果：

- 匹配要素数、匹配边数
- 未匹配和多匹配要素数
- 当前 Profile 是否具备可覆盖的限制存储

预检基于当前已加载图，不包含同一建图计划中尚未导入的 OSM 或新增道路。正式建图时仍会按计划顺序重新匹配。
`add` 模式的 OSM/PBF 在预检中只确认文件可读并返回原生流式导入标记，不会解析全部节点和道路；这也包括同一批次中的第二个及后续 OSM 文件。

### 开始建图

```http
POST /gr/build-sources/build
```

接口返回 `202 Accepted`，客户端通过 `GET /gr/build-sources` 轮询 `status.state`。`status.source_version_id` 对应该次建图尝试使用的完整来源版本：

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

返回成功建图后自动生成的数据源快照，包含 `source_version_id`、Profile 和完整来源配置。

### 删除数据源管理记录

```http
DELETE /gr/build-sources/managed/{id}
```

仅删除管理记录，不删除原始数据文件，也不重建或删除当前路由图。
