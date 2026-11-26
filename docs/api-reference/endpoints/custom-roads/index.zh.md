# 自定义路网动态加载（Custom Roads）

本实例支持在服务运行期间把 GeoJSON 路网加载进已构建的路网图，**无需重启服务**；建图阶段还可以直接读取 GeoPackage、Shapefile、GeoJSON 和 CSV，把外部道路拓扑写入引擎图。适用于临时道路、自有路网接入、演习区域道路，以及对已有道路覆盖限高/限宽/限重等通行限制的场景。

::: warning 适用范围
- 仅对 `driving-*` 路网 profile（`driving-car` / `driving-hgv` / `driving-military`）生效。
- 更新会重建整体位置索引与 CH 预计算结构，耗时随图规模增长；更新期间其他图相关请求返回 `503`。
- 启用 LM / Core / Fast-Isochrone 预计算的 profile 会拒绝更新（当前默认配置未启用）。
:::

## 1. 快速开始

### 1.1 新增道路

```bash
curl -X POST "http://localhost:8082/gr/custom-roads?profiles=driving-car&mode=add&snap_radius=25" \
  -H "Content-Type: application/json" \
  --data-binary @new-road.geojson
```

### 1.2 覆盖已有道路限制属性

```bash
curl -X POST "http://localhost:8082/gr/custom-roads?profiles=driving-hgv&mode=overlay&match_tolerance=20&overlay_tags=maxheight,maxweight" \
  -H "Content-Type: application/json" \
  --data-binary @restriction.geojson
```

### 1.3 使用演示页面

访问 <http://localhost:8082/gr/gr-cesium-test.html>，切换到「路网管理」标签页：

1. 选择 GeoJSON 文件；
2. 勾选目标 profile、选择模式、设置吸附半径或匹配容差；
3. 点击「加载到路网」，结果区展示每个 profile 新增节点/边数量、位置索引与 CH 重建耗时；
4. 「刷新已保存记录」可查看持久化的动态路网记录。

### 1.4 建图阶段固化道路

如果希望重新建图后仍保留新增/替换道路，并且不使用 `custom-roads/` 持久化目录，可以配置 `sources`：

```yaml
ors:
  engine:
    profile_default:
      build:
        custom_roads:
          replay_storage: false
          mode: overlay
          match_tolerance: 20
          snap_radius: 40
          overlay_tags: [maxheight, maxwidth, maxweight]
          sources:
            - file: ./data/custom-roads-sample.geojson
              mode: overlay
            - file: ./data/custom-roads-add-test.geojson
              mode: add
```

`sources` 会按配置顺序在建图阶段执行。存在 OSM 来源时，外部道路在 OSM 导入完成后写入；没有 OSM 来源时，引擎从空图开始，完全由外部来源建图。每个来源可以单独指定 `mode`、吸附半径、匹配容差、覆盖字段和默认标签。图文件本身会包含这些新增或替换结果，因此服务重启时直接加载即可。

这种方式的边界是：重建图仍然需要 `sources` 指向的原始路网文件。图文件是最终构建产物，不会反向生成可重建的源数据。

如果需要“校验后发布、保留历史版本、失败回滚”，请使用[路网版本管理](../road-networks/index.zh.md)。建图配置可通过 `managed_network_id` 直接引用该路网的当前激活版本。

### 1.5 使用 GeoPackage、Shapefile 或 CSV 直接建图

不配置 `source_file`，只配置 `custom_roads.sources`，即可完全使用外部路网建图：

```yaml
ors:
  engine:
    profile_default:
      build:
        source_file:
        preparation:
          min_network_size: 0
        custom_roads:
          replay_storage: false
          mode: add
          snap_radius: 0
          tags:
            highway: residential
          sources:
            - file: ./data/roads.gpkg
              layer: roads
              road_class_column: road_type
              speed_column: speed_kph
              direction_column: direction
              access_column: access_car
              name_column: road_name
```

`format` 通常不需要配置，引擎会根据 `.gpkg`、`.shp`、`.geojson`/`.json`、`.csv` 自动识别；扩展名不可靠时可以显式设置：

小型测试路网建议把 `preparation.min_network_size` 设为 `0`，避免少于默认 200 条边的独立网络在建图清理阶段被标记为不可路由。

```yaml
sources:
  - file: ./data/roads.bin
    format: geopackage
    layer: roads
```

Shapefile 会自动读取同名 `.dbf`、`.shx` 和 `.prj` 文件，并把坐标系转换到 `EPSG:4326`：

```yaml
sources:
  - file: ./data/roads.shp
    road_class_column: fclass
    speed_column: speed
    direction_column: oneway
```

CSV 建议使用“节点表 + 边表”：

```text
nodes.csv
node_id,lon,lat
A,120.1000,23.1000
B,120.2000,23.2000
C,120.3000,23.3000

edges.csv
from_node_id,to_node_id,wkt,road_class,direction,speed_kph,access,name
A,B,"LINESTRING (120.1000 23.1000, 120.1500 23.1500, 120.2000 23.2000)",primary,forward,40,true,Main Road
B,C,"LINESTRING (120.2000 23.2000, 120.3000 23.3000)",secondary,both,30,true,Side Road
```

配置方式：

```yaml
sources:
  - file: ./data/edges.csv
    format: csv
    nodes_file: ./data/nodes.csv
    delimiter: ","
    charset: UTF-8
```

显式提供 `from_node_id` 和 `to_node_id` 时，节点身份优先于坐标去重，因此共享 ID 的边会连接到同一个图节点。`direction` 支持：

- `forward`、`yes`、`true` 或 `1`：正向通行
- `backward`、`reverse` 或 `-1`：反向通行
- `both`、`bidirectional`、`no` 或 `false`：双向通行

建图前会自动执行拓扑归一化：

- 不同来源线的端点距离在 `endpoint_snap_tolerance` 内时合并为同一节点。
- 不同道路在中段交叉时自动插入路口并切分为多条边。
- `bridge`、`tunnel` 或不同 `layer` 的交叉默认不连通。
- 同一要素内部的普通折点仍作为边几何保留，不会误拆成独立路段。

推荐配置：

```yaml
sources:
  - file: ./data/roads.gpkg
    layer: roads
    snap_radius: 0
    endpoint_snap_tolerance: 1.0
    intersection_tolerance: 1.0
    split_intersections: true
```

`snap_radius` 用于将新节点吸附到已有图节点；`endpoint_snap_tolerance` 用于发现来源内部两个相近端点；`intersection_tolerance` 用于合并近似相同的交叉点。

外部字段可通过统一的属性映射转换为 OSM 标签：

```yaml
sources:
  - file: ./data/roads.gpkg
    layer: roads
    property_mapping:
      road_type: highway
      speed_kph: maxspeed
      direction: oneway
      access_car: motorcar
      road_name: name
```

自行车、步行和轮椅相关字段也会自动归一化为 OSM 标签：

| 外部字段别名 | OSM 标签 |
| --- | --- |
| `bicycle_access`、`bike_access`、`access_bike` | `bicycle` |
| `foot_access`、`walking_access`、`access_foot` | `foot` |
| `wheelchair_access`、`wheelchair_accessible` | `wheelchair` |
| `surface_type`、`pavement_type` | `surface` |
| `smoothness_type`、`ride_quality` | `smoothness` |
| `track_type`、`track_grade` | `tracktype` |
| `sac_scale`、`hiking_scale` | `sac_scale` |
| `bike_direction`、`bicycle_direction` | `oneway:bicycle` |
| `foot_direction`、`walking_direction` | `oneway:foot` |
| `gradient` | `incline` |
| `width_m` | `width` |
| `curb` | `kerb` |

这些标签会同时参与 GraphHopper Profile flags、object EncodedValue，以及 ORS 的
`WaySurfaceType`、`WayCategory`、`TrailDifficulty`、`HeavyVehicle` 和 `Wheelchair`
扩展存储构建。

### 1.6 转向限制

外部路网可以通过 CSV 提供基于显式节点 ID 的转向限制：

```text
turn-restrictions.csv
from_node_id,via_node_id,to_node_id,restriction
A,B,C,no_right_turn
C,B,A,no_left_turn
A,B,D,only_straight_on
```

```yaml
sources:
  - file: ./data/edges.csv
    nodes_file: ./data/nodes.csv
    turn_restrictions_file: ./data/turn-restrictions.csv
```

支持 `no_*` 和 `only_*` 两类 OSM 转向限制，也支持 `except` 和
`restriction:bicycle`、`restriction:motorcar` 等 Profile 限定字段。转向限制引用的
`from_node_id`、`via_node_id` 和 `to_node_id` 必须来自显式节点字段，不能引用自动生成的交叉点。

建图入口支持四种格式；运行时 `/custom-roads` 上传接口仍只接收 GeoJSON。

## 2. 请求参数

| 参数 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `profiles` | string / 可重复 | 全部已加载 profile | 目标 profile，支持逗号分隔或重复传参；`all` 表示全部 |
| `mode` | string | `add` | `add`：新增道路；`overlay`：覆盖已有道路属性 |
| `snap_radius` | double | 25 | `add` 模式下新节点吸附到已有节点的最大距离（米），`0` 表示不吸附 |
| `match_tolerance` | double | 20 | `overlay` 模式下与已有 OSM 边的最大匹配距离（米） |
| `overlay_tags` | string / 可重复 | 全部限制字段 | `overlay` 模式要覆盖的字段 |
| `persist` | boolean | `true` | 是否把本次 GeoJSON 写入存储目录，供配置允许时重新建图重放 |

请求体为原始 GeoJSON，支持 `FeatureCollection`、`Feature`、`LineString`、`MultiLineString`。

`add` 模式下要素的 `properties` 会作为 OSM 标签写入；未提供 `highway` 时默认按 `highway=track` 处理。

`overlay` 模式支持的字段：`maxheight`、`maxwidth`、`maxweight`、`maxlength`、`maxaxleload`、`maxgradient`、`maxforddepth`、`maxbridgeload`。

## 3. 响应

```json
{
  "mode": "add",
  "profiles": ["driving-car"],
  "nodes_added": 12,
  "edges_added": 11,
  "matched_edges": 0,
  "index_rebuild_ms": 4200,
  "ch_rebuild_ms": 31500,
  "total_ms": 35800,
  "stored_record": {
    "file_name": "dynamic-1763500000000-1a2b3c4d.json",
    "path": "D:\\Code\\Geovis-Route\\custom-roads\\dynamic-1763500000000-1a2b3c4d.json"
  },
  "details": [
    {
      "profile": "driving-car",
      "nodes_added": 12,
      "edges_added": 11,
      "total_nodes": 1456789,
      "total_edges": 1876543,
      "matched_features": 0,
      "matched_edges": 0,
      "skipped": 0,
      "import_ms": 120,
      "index_rebuild_ms": 4200,
      "ch_rebuild_ms": 31500,
      "total_ms": 35800
    }
  ]
}
```

## 4. 持久化与重放

- `persist=true` 时，请求内容与参数会写入 `custom_roads.storage_dir`（默认 `./custom-roads`）。
- 图数据本身会 `flush` 到 `graphs/<profile>`，重启后直接加载，动态道路仍然存在。
- 删除 `graphs/<profile>` 重新建图时，会读取存储目录并按 profile 过滤后自动重放，日志输出“已重放动态路网 N 条”。
- 设置 `custom_roads.replay_storage: false` 后，建图不再读取 `storage_dir`；此时应把需要长期保留的道路放入 `custom_roads.sources`，运行期临时试验使用 `persist=false`。

## 5. 查询已保存记录

```bash
curl "http://localhost:8082/gr/custom-roads"
```

返回 `records` 数组，包含文件名、目标 profile、模式、参数、保存时间与文件大小。

## 6. 并发与失败处理

- 更新持有全局写锁，其他读取路网的请求最多等待 2 秒，仍无法获取读锁则返回 `503`：
  ```json
  {"error":"路网更新中，请稍后重试"}
  ```
- 已有更新正在执行时再次调用更新接口返回 `409`。
- 参数错误、GeoJSON 无法解析返回 `400`。
- 更新失败时返回 `500`，并把图恢复为冻结状态；已成功更新的前置 profile 不会回滚。

## 7. 已知限制

- 外部来源内部的交叉线会自动切分；但新增道路与**已有 OSM 边**的中段交叉仍只会吸附到最近节点，不会原位打断已有边。
- 每次更新都会重建位置索引与 CH，图越大耗时越长（当前台湾数据约数十秒/profile）。
- 更新不重建 Subnetwork、Core、LM、Fast-Isochrone 等派生结构；启用这些预计算时接口直接拒绝更新。
- 若已加载图没有挂载 HeavyVehicle 扩展存储（日志中 `hgvStorage=false`），overlay 会将 `maxheight`、`maxwidth`、`maxweight`、`maxlength`、`maxaxleload` 写入边上的 EncodedValue；`driving-hgv` 请求携带 `options.profile_params.restrictions` 时，路由会回退读取这些值并规避超限边。仅由 HeavyVehicle 存储保存的车型专用通行或危险品限制无法通过该回退路径判断。
