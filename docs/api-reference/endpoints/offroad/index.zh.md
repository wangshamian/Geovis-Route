# 越野路径（Off Road Routing）

越野路径是本实例在标准 openrouteservice 端点之外提供的扩展能力：**不依赖 OSM 路网**，直接依据数字高程模型（DEM）的坡度，在任意起终点之间搜索一条可通行的折线路径。

适用于山地、林区、荒野、海岛等无路网或路网稀疏区域，也适合快速判断两点之间“地形上是否走得通”。

::: tip 与 Directions 端点的区别

| 维度 | Directions（`/directions`） | 越野路径（`/offroad`） |
| --- | --- | --- |
| 依赖数据 | OSM 路网图 | SRTM 高程瓦片 |
| 通行判定 | 道路等级、交通规则、路面属性 | 网格坡度是否超过阈值 |
| 结果形态 | 贴合道路的 LineString + 转向指令 | 平滑折线，无转向指令 |
| 适用区域 | 有路网覆盖的区域 | 任意有高程数据的区域 |
| 计算耗时 | 毫秒级 | 数百毫秒至数秒（随网格数量增长） |

:::

## 1. 快速开始

### 1.1 调用接口

```bash
curl -X POST http://localhost:8082/gr/offroad \
  -H "Content-Type: application/json" \
  -d '{
    "coordinates": [[121.517089, 25.047764], [121.572668, 25.026994]],
    "grid_interval": 300,
    "max_slope": 20,
    "vehicle": "offroad-car"
  }'
```

`coordinates` 使用 **WGS84 经纬度**，格式为 `[[lon, lat], ...]`，当前仅支持两个坐标（起点、终点），顺序任意。

### 1.2 使用演示页面

访问 <http://localhost:8082/gr/gr-cesium-test.html>，切换到「越野路径」标签页：

1. 在地球上点击选择起点，再点击选择终点；选满两个点后自动计算。
2. 页面会自动切换为「高德卫星影像」底图，便于判读地形。
3. 结果面板显示距离、预计耗时、坡度统计与障碍数量，下方绘制高程剖面图。
4. 可点击「演示」按钮使用内置的台北示例点。

## 2. 工作原理

### 2.1 总体流程

```
起终点
  ↓ ① 构造走廊式搜索范围
  ↓ ② 按 grid_interval 划分网格，逐格采样高程计算坡度与地表覆盖类别
  ↓ ③ 坡度超过 max_slope 或落在禁行地表（水体/湿地/冰雪/红树林）的网格标记为障碍
  ↓ ④ A* 八邻域搜索，代价为坡度与地表折减后的通行时间
  ↓ ⑤ 视线拉直 → Douglas-Peucker 抽稀 → Chaikin 平滑
  ↓ ⑥ 等距重采样计算高程剖面与统计
输出：LineString + summary + surfaces + elevation + water_depth + barriers
```

### 2.2 走廊式搜索范围

如果直接用起终点包围盒扩边，长距离路径的搜索面积会呈平方增长。本实现改为按起终点直线距离 `D` 构造走廊：

```
h = clamp(0.5 × D, 1500 m, 8000 m)
h = max(h, 3 × grid_interval)          // 至少覆盖几个网格
搜索范围 = 起终点包围盒向四周各扩展 h
```

相比“包围盒放大 5 倍”，台北示例的搜索网格由约 4000 个降到约 1240 个，计算量与返回的障碍面数量同步下降。

### 2.3 网格与坡度计算

- 网格行方向为纬度（`y`），列方向为经度（`x`），行列数由 `经纬度跨度 / grid_interval` 向上取整得到。
- 每个网格内（含左下相邻区域）按 1/3 网格边长布设 **12 个规则采样点**，取其中最高点与最低点：

```
坡角 = atan(最高点与最低点的高差 / 两点的水平距离)
```

- 坡角 ≤ `max_slope` 的网格可通行，> `max_slope` 的网格记为障碍。
- **起终点所在网格始终放行**，避免用户选点恰好落在陡坡上直接无解。

### 2.4 地表覆盖约束（WorldCover）

启用 `ors.offroad.worldcover_image` 与 `worldcover_meta` 后，每个网格中心还会查询一次 ESA WorldCover 地表类别：

| 类别 | 处理方式 |
| --- | --- |
| 冰雪、水体、湿地、红树林 | **禁行**，网格直接关闭，A* 会绕开这些区域 |
| 林地、灌丛、建成区、裸地、苔藓 | 可通行，越野速度按类别折减 |
| 耕地、草地 | 可通行，折减很小或不变 |
| 无数据 / 范围外 | 按可通行、不折减处理 |

- 禁行网格与坡度超限网格一起返回在 `barriers` 中，并按类别统计在 `summary.blocked_cells` / `summary.blocked_surfaces`。
- 折减系数参与 A* 的移动代价，路径会主动绕开林地、建成区等慢速地表，而不只是规避禁行区。
- 折减同时体现在 `summary.duration` 上，因此同样的里程在林地中的预计耗时明显长于草地。
- 响应中的 `surface_timeline` 按时间顺序给出“何时进入何种地形、实际速度、该地形走了多远”，便于解释耗时构成。

### 2.5 A* 搜索

- 八邻域扩展，单步代价为**通行时间（秒）**：

```
单步耗时 = 两点距离 / 折减后速度
折减后速度 = 基准速度 × 坡度衰减系数 × 地表折减系数
```

- 坡度衰减按行驶方向区分：上坡衰减更快，下坡更平缓；基准速度由 `vehicle` 决定。
- 启发函数使用 octile 距离换算的时间下界：

```
h = octile × grid_interval / (基准速度 / 3.6)
```

  基准速度是所有折减系数的上界，因此启发式可采纳，A* 仍得到时间最优路径。
- 斜向移动时，若两侧正交网格同时是障碍，则禁止穿越，避免从障碍拐角“挤过去”。
- 完成条件为出队节点等于终点网格；不存在可行路径时返回空几何。

### 2.6 路径后处理

格心连线天然带有阶梯状锯齿，且比真实直线略长，因此做了三步处理：

1. **视线拉直**：从当前锚点出发，尽量连接到最远的、连线全程落在可通行网格内的路径点（每格采样 4 次校验）。
2. **Douglas-Peucker 抽稀**：垂直距离阈值取 `0.5 × grid_interval`，在等距投影的米制坐标上计算。
3. **Chaikin 平滑**：对抽稀后的折线做一次切角平滑，使拐角过渡自然；首尾点保持为真实选点。

::: warning 注意
抽稀后的路径点数量可能很少（例如地形平缓时为 2 个点，即起终点直连），这属于正常结果，表示直线方向确实不存在坡度超限的网格。
:::

### 2.7 高程剖面与坡度统计

- 沿最终路径按等距重采样，采样间距不小于 30 m，最多返回 128 个采样点。
- 每个采样点包含累计距离、高程与原始 WGS84 经纬度，供前端剖面与地图联动使用。
- 剖面坡度由相邻采样点计算，与网格坡度是两个不同尺度的度量：

| 指标 | 计算方式 | 尺度 |
| --- | --- | --- |
| 网格坡度（通行判定） | 格内 5 点（四角+中心）或 12 点最高/最低点高差 ÷ 水平距离，`grid_interval` < 100 m 用 5 点，否则用 12 点 | 约 `grid_interval` |
| 剖面坡度（`summary.max_slope`） | 相邻剖面点高差 ÷ 水平距离 | 约 30–100 m |

因此 `summary.max_slope` **可能大于** `max_slope`，后者是判定阈值，前者是路径沿线的实际地形坡度。

### 2.8 水深剖面与涉水判断

- 沿与高程剖面相同的路径站点采样离线水深栅格，最多 128 个点。
- 同一连续水域内的采样点会切分为一个涉水段，返回最大水深、涉水里程与最深点坐标。
- `maximum_ford_depth` 表示车辆允许的最大涉水深度。路径最大水深超过该值时，`summary.exceeds_ford_depth` 为 `true`。
- 水深只来自图层真实像元，非水域、图层范围外或像元值为 0 时返回“无数据”，不会用 0 冒充浅水。

当前内置 `bathymetry/gebco-taiwan.png` 来自 GEBCO 2026 的 15 角秒近海海底地形，适合判断近岸水域深浅，不包含实时河流、水库或涉水点深度。若要用于内河或工兵涉水判定，应替换为更高分辨率的本地水深栅格。

## 3. 接口说明

### 3.1 请求

`POST /offroad`，`Content-Type: application/json`

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- | --- |
| `coordinates` | `number[][]` | 是 | — | `[[lon, lat], ...]`，至少 2 个点，当前只取首尾两个点 |
| `grid_interval` | `number` | 否 | `50` | 网格边长（米），允许范围 `10 ~ 1000` |
| `max_slope` | `number` | 否 | `20` | 最大可通行坡度（度），允许范围 `1 ~ 60` |
| `vehicle` | `string` | 否 | `offroad-car` | 交通工具，用于估算耗时，可选值见下表 |
| `maximum_ford_depth` | `number` | 否 | 随车型 | 车辆最大涉水深度（米），允许范围 `0 ~ 10` |
| `military_type` | `string` | 否 | `wheeled` | 军车类型：`wheeled`、`tracked`、`logistics` |
| `restrictions` | `object` | 否 | — | 军车物理通过性与数据策略，详见下文 |
| `avoid_polygons` | GeoJSON Geometry | 否 | — | 任务禁行区，网格中心落入面内时禁止通行 |
| `data_policy` | `string` | 否 | `warn` | 数据缺失策略：`warn` 或 `block` |

交通工具与平均通行速度：

| `vehicle` | 含义 | 平均速度 |
| --- | --- | --- |
| `offroad-car` | 越野车 | 20 km/h |
| `offroad-truck` | 越野卡车 | 15 km/h |
| `military-wheeled` | 轮式军车 | 30 km/h |
| `military-tracked` | 履带军车 | 20 km/h |
| `military-logistics` | 后勤运输 | 15 km/h |
| `motorcycle` | 摩托车 | 35 km/h |
| `bicycle` | 自行车 | 12 km/h |
| `foot` | 徒步 | 5 km/h |

`vehicle` 决定越野基准速度，进而影响 A* 的时间代价、路径选择与 `summary.duration`。直接使用 `military-wheeled`、`military-tracked` 或 `military-logistics` 时，服务会自动推导对应军车类型和通过性默认值；旧请求中的 `vehicle=military-hybrid` 与独立 `military_type` 仍然兼容。

车型默认最大涉水深度：越野车 `0.5 m`、越野卡车 `0.8 m`、轮式军车 `0.8 m`、履带军车 `1.0 m`、后勤运输 `0.5 m`、摩托车 `0.3 m`、自行车 `0.2 m`、徒步 `0.5 m`。

#### 3.1.1 军车限制

`restrictions` 支持以下字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `maximum_gradient` | number | 最大爬坡能力，单位百分比，例如 `36.4` 表示约 20° |
| `maximum_ford_depth` | number | 最大涉水深度，单位米 |
| `maximum_bridge_load` | number | 可通过桥梁承载，单位吨；混合路由用于公路边过滤 |
| `max_lateral_slope` | number | 最大横向坡度，单位度；当前无独立横坡数据时返回警告 |
| `min_ground_bearing_kpa` | number | 最小地面承载力，单位 kPa；当前无承载力数据时返回警告 |
| `height` / `width` / `length` | number | 车辆外廓尺寸，单位米 |
| `weight` / `axleload` | number | 车辆重量与轴荷，单位吨 |
| `hazmat` | boolean | 是否运输危险品 |
| `data_policy` | string | 水深等关键数据缺失时的处理方式 |

有效最大坡度按 `max_slope` 与 `maximum_gradient` 中更严格者计算：

```text
effective_max_slope = min(
  max_slope,
  atan(maximum_gradient / 100) × 180 / π
)
```

军车限制示例：

```json
{
  "coordinates": [[121.517089, 25.047764], [121.572668, 25.026994]],
  "grid_interval": 50,
  "max_slope": 20,
  "vehicle": "military-tracked",
  "military_type": "tracked",
  "restrictions": {
    "maximum_gradient": 57.7,
    "maximum_ford_depth": 1.0,
    "maximum_bridge_load": 40,
    "height": 3.4,
    "width": 3.2,
    "weight": 35,
    "axleload": 12,
    "data_policy": "block"
  },
  "avoid_polygons": {
    "type": "Polygon",
    "coordinates": [[
      [121.54, 25.03],
      [121.55, 25.03],
      [121.55, 25.04],
      [121.54, 25.03]
    ]]
  }
}
```

水深超过 `maximum_ford_depth` 时网格直接关闭；水深未超限时允许涉水，但越野速度按 `0.35` 折减。水深数据缺失时：

- `data_policy=block`：水体网格关闭。
- `data_policy=warn`：返回警告；由于缺少可涉水证据，水体网格仍按 WorldCover 禁行处理。

### 3.1.2 混合路由限制

`POST /hybrid` 复用上述限制，并增加 `hybrid_constraints`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `max_offroad_ratio` | number | 最大越野比例，范围 `0 ~ 1` |
| `max_mode_switches` | integer | 最大公路/越野切换次数 |
| `allow_offroad_bypass` | boolean | 是否允许从越野绕过受限道路；默认 `false` |

```json
{
  "coordinates": [[121.517089, 25.047764], [121.572668, 25.026994]],
  "grid_interval": 50,
  "max_slope": 20,
  "vehicle": "military-hybrid",
  "profile": "driving-military",
  "military_type": "logistics",
  "strategy": "road",
  "restrictions": {
    "maximum_gradient": 26.8,
    "maximum_ford_depth": 0.5,
    "maximum_bridge_load": 40,
    "height": 3.4,
    "width": 3.0,
    "weight": 28,
    "axleload": 10,
    "data_policy": "block"
  },
  "hybrid_constraints": {
    "max_offroad_ratio": 0.35,
    "max_mode_switches": 3,
    "allow_offroad_bypass": false
  }
}
```

混合路由的公路边依次执行基础通行权、限高限宽、坡度和涉水、桥载检查。同一网格有多条道路时，选择满足全部限制后速度最高的道路。比例或切换次数不满足时，服务会先提高越野/切换代价重新搜索；仍不满足则返回空路径和 `constraint_violations`。

### 3.1.3 动态涉水 GeoTIFF 多图层

正式动态涉水评估通过 `water_model` 选择水域模型：

```json
{
  "water_model": {
    "domain": "taiwan-dynamic-water",
    "scenario": "rising-water",
    "observation_time": "2026-11-30T12:00:00+08:00",
    "water_surface_mode": "scenario",
    "data_policy": "block"
  }
}
```

水域模型目录由 `ors.offroad.water_model_root` 配置，每个域包含：

- `manifest.json`
- 水下 DEM、水面高程、流速、承载力、软化程度、涨水速度等 GeoTIFF。
- `vectors/water_crossings.geojson` 涉水点、ford、桥梁和涵洞。
- `scenarios/*.json` 水位和条件场景。

当前提供两个水域模型：

| `domain` | 覆盖范围 | 用途 |
| --- | --- | --- |
| `taiwan-dynamic-water` | `118.15E~122.10E, 21.80N~26.40N`，包含台湾本岛、澎湖、金门、马祖、绿岛和兰屿 | 全台覆盖、接口和筛选回归 |
| `taipei-military-test` | 台北测试区 | 精细阈值和桥涵控制实验 |

全台模型使用 GEBCO 提供近岸和海底河床、WorldCover 提供水体和湿地范围；内河水深、流速、承载力、软化程度和涨水速度是合成测试字段，不能直接用于现地涉水决策。

`water_surface_mode` 当前支持 `scenario` 和 `raster`。`scenario` 按场景文件覆盖水面、流速或河床图层；`raster` 直接使用清单中的当前栅格。水位站、潮位模型和人工水位适配器尚未接入。

每个图层可声明 `vertical_datum`、`vertical_offset_to_common_m` 和 `sha256`。不同垂直基准必须提供转换偏移，否则模型拒绝加载；存在 `sha256` 时会校验文件完整性。

运行时水深：

```text
water_depth = water_surface - bed_elevation
effective_bearing_kpa = bed_bearing_kpa × (1 - softness)
```

新增限制字段：

| 字段 | 说明 |
| --- | --- |
| `maximum_ford_length` | 最大涉水长度（米） |
| `maximum_flow_velocity_mps` | 最大允许流速（m/s） |
| `maximum_bed_softness` | 最大河床软化程度，0～1 |
| `maximum_entry_slope` | 最大入口坡度（度） |
| `maximum_exit_slope` | 最大出口坡度（度） |
| `maximum_water_rise_m_per_h` | 最大水位上涨速度（m/h） |
| `minimum_crossing_width_m` | 最小涉水点或桥涵净宽（米） |
| `safety_margin_depth_m` | 水深安全余量（米） |
| `safety_margin_width_m` | 单侧宽度安全余量（米） |

响应增加：

- `water_model`：水域、场景、观测时间和垂直基准。
- `water_crossings`：每个涉水设施的当前水深、预测水深、流速、有效承载力、净宽、净高、桥载、坡度和拒绝原因。
- `dynamic_water`：沿路径的动态水深、流速、承载力和涨水速度采样。

ford 使用水深、涉水长度、流速、河床承载力、软化和进出口坡度；桥涵使用净宽、净高和结构承载，不套用 ford 的河床条件。`summary` 同时返回 `blocked_by_length`、`blocked_by_height` 和 `blocked_by_bridge_load` 等计数。

当前纯越野栅格的连续涉水长度尚未作为 A* 资源状态累计，因此 `maximum_ford_length` 主要由 ford、低水位道路和涵洞矢量精确执行；连续河网仍需后续增加连通水域组件或资源约束 A*。

### 3.2 响应

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `geometry` | GeoJSON LineString | 路径折线，WGS84 经纬度，顺序为起点 → 终点 |
| `grid_interval` | number | 实际使用的网格边长 |
| `max_slope` | number | 实际使用的坡度阈值 |
| `vehicle` | string | 实际使用的交通工具 |
| `speed_kmh` | number | 该交通工具的基准越野速度（km/h） |
| `point_count` | number | 路径折线点数量 |
| `surfaces` | object[] | 沿途经过的地表构成，按里程从多到少：`label`、`distance`（米）、`speed_factor` |
| `surface_timeline` | object[] | 按时间顺序的地形片段：`label`、`start_distance`（米，从起点算起）、`start_time`（秒）、`duration`（秒）、`distance`（米）、`speed_kmh`（实际速度）、`speed_factor` |
| `summary.distance` | number | 路径长度（米），保留 1 位小数 |
| `summary.duration` | number | 预计耗时（秒），按坡度衰减与地表折减后的速度累计 |
| `summary.max_slope` | number | 剖面最大坡度（度） |
| `summary.avg_slope` | number | 剖面平均坡度（度），按距离加权 |
| `summary.ascend` | number | 累计爬升（米） |
| `summary.descend` | number | 累计下降（米） |
| `summary.barrier_count` | number | 障碍网格数量（坡度超限 + 禁行地表，合并前） |
| `summary.blocked_cells` | number | 因坡度、地表或军车限制被排除的网格数量 |
| `summary.blocked_surfaces` | object | 禁行网格按原因统计，如 `{"水深超限": 20, "湿地": 3}` |
| `summary.ford_depth_limit` | number | 本次请求使用的车辆最大涉水深度（米） |
| `summary.max_water_depth` | number \| null | 路径沿线采样到的最大水深（米） |
| `summary.water_distance` | number | 连续有水深数据的路径里程（米） |
| `summary.water_crossings` | number | 路径经过的连续水域数量 |
| `summary.exceeds_ford_depth` | boolean | 最大水深是否超过车辆涉水限值 |
| `summary.blocked_road_cells` | number | 混合路由中因军车限制关闭的道路网格数量 |
| `summary.mode_switches` | number | 混合路由公路/越野切换次数 |
| `summary.offroad_ratio` | number | 越野里程占总里程百分比 |
| `constraints` | object | 本次实际生效的军车与任务限制 |
| `warnings` | string[] | 横坡、地面承载力等数据不完整时的提示 |
| `constraint_violations` | string[] | 最大越野比例或切换次数未满足时的说明 |
| `message` | string | 仅在无可行路径时返回，说明可调整的方向 |
| `elevation.distance` | number | 剖面总长度（米） |
| `elevation.min` / `elevation.max` | number | 沿线最低 / 最高高程（米） |
| `elevation.samples` | object[] | 剖面采样点：`distance`（米）、`ele`（米）、`lon`、`lat`；有水深时附带 `water_depth` |
| `water_depth.source` | string | 水深数据来源 |
| `water_depth.vertical_datum` | string | 水深垂直基准 |
| `water_depth.max_depth` / `min_depth` | number \| null | 采样到的最大 / 最小水深（米） |
| `water_depth.max_depth_point` | object | 最大水深点：`distance`、`water_depth`、`lon`、`lat` |
| `water_depth.crossings` | object[] | 连续水域：起止距离、涉水里程、最大水深与 `points` |
| `water_depth.samples` | object[] | 水深采样点：`sample_index`、`distance`、`water_depth`、`lon`、`lat` |
| `barriers` | GeoJSON Polygon / MultiPolygon | 不可通行区域（坡度超限或地表禁行），相邻网格已合并为面 |

当高程数据不可用时，响应中不会包含 `elevation` 与 `summary` 中的坡度/爬升字段。未配置水深栅格时不会返回 `water_depth`；配置了但路径不经过水深覆盖区时，`water_depth.available` 为 `false`。

### 3.3 响应示例

```json
{
  "geometry": {
    "type": "LineString",
    "coordinates": [
      [121.517089, 25.047764],
      [121.572668, 25.026994]
    ]
  },
  "grid_interval": 300.0,
  "max_slope": 20.0,
  "vehicle": "offroad-car",
  "speed_kmh": 20.0,
  "point_count": 2,
  "surfaces": [
    { "label": "林地", "distance": 3820, "speed_factor": 0.6 },
    { "label": "草地", "distance": 1560, "speed_factor": 1.0 },
    { "label": "建成区", "distance": 677, "speed_factor": 0.6 }
  ],
  "surface_timeline": [
    { "index": 1, "label": "草地", "start_distance": 0, "start_time": 0, "duration": 281, "distance": 1560, "speed_kmh": 20.0, "speed_factor": 1.0 },
    { "index": 2, "label": "林地", "start_distance": 1560, "start_time": 281, "duration": 1046, "distance": 3820, "speed_kmh": 13.1, "speed_factor": 0.6 },
    { "index": 3, "label": "建成区", "start_distance": 5380, "start_time": 1327, "duration": 135, "distance": 677, "speed_kmh": 18.1, "speed_factor": 0.6 }
  ],
  "summary": {
    "distance": 6057.0,
    "duration": 1462,
    "max_slope": 35.5,
    "avg_slope": 3.6,
    "ascend": 227.0,
    "descend": 168.0,
    "barrier_count": 26,
    "blocked_cells": 23,
    "blocked_surfaces": { "水体": 20, "湿地": 3 },
    "ford_depth_limit": 0.5,
    "max_water_depth": 3.8,
    "water_distance": 245.0,
    "water_crossings": 1,
    "exceeds_ford_depth": true
  },
  "elevation": {
    "distance": 6057.0,
    "min": 5.0,
    "max": 88.0,
    "ascend": 227.0,
    "descend": 168.0,
    "max_slope": 35.5,
    "avg_slope": 3.6,
    "samples": [
      { "distance": 0.0, "ele": 6.0, "lon": 121.517089, "lat": 25.047764 },
      { "distance": 476.9, "ele": 12.0, "lon": 121.521465, "lat": 25.046129 }
    ]
  },
  "water_depth": {
    "available": true,
    "source": "GEBCO 2026 Grid",
    "vertical_datum": "Mean sea level",
    "resolution_m": 423.4,
    "distance": 6057.0,
    "water_distance": 245.0,
    "crossings_count": 1,
    "max_depth": 3.8,
    "min_depth": 0.6,
    "max_depth_point": {
      "sample_index": 84,
      "distance": 4021.5,
      "water_depth": 3.8,
      "lon": 121.548123,
      "lat": 25.034122
    },
    "crossings": [
      {
        "start_distance": 3880.0,
        "end_distance": 4125.0,
        "distance": 245.0,
        "max_depth": 3.8
      }
    ],
    "samples": [
      { "sample_index": 83, "distance": 3880.0, "water_depth": 0.6, "lon": 121.5462, "lat": 25.0351 }
    ]
  },
  "barriers": {
    "type": "MultiPolygon",
    "coordinates": [ [ [ [121.5159, 25.0451], [121.5186, 25.0451], [121.5186, 25.0480], [121.5159, 25.0451] ] ] ]
  }
}
```

### 3.4 错误响应

错误统一返回 HTTP 400，响应体为 `{"error": "错误说明"}`：

| 场景 | 错误信息 |
| --- | --- |
| 坐标不足 | `coordinates 至少需要起点和终点两个坐标` |
| 坐标格式错误 | `坐标格式应为 [经度, 纬度]` |
| 坐标为空或 NaN | `坐标不能为空或 NaN` |
| 坐标越界 | `坐标超出范围：经度需在 -180~180，纬度需在 -90~90` |
| 网格间距越界 | `grid_interval 需在 10~1000 米之间` |
| 坡度阈值越界 | `max_slope 需在 1~60 度之间` |
| 交通工具不支持 | `不支持的 vehicle：{value}，可选值：...` |
| 涉水深度越界 | `maximum_ford_depth 需在 0~10 米之间` |
| 网格数量超限 | `网格数量 {n} 超过上限 500000，请增大 grid_interval 或缩短起终点距离` |
| 采样阶段超时 | `越野路径计算超时（超过 60000 毫秒），请增大网格间距或缩短起终点距离` |
| 搜索阶段超时 | `越野路径搜索超时（超过 60000 毫秒），请增大网格间距或缩短起终点距离` |

以下情况返回 HTTP 200 而非错误：坡度阈值过严导致起终点之间不存在可行路径。此时 `geometry.coordinates` 为空数组，`point_count` 为 0，并附带 `message` 字段说明原因。

## 4. 参数选择与调优

### 4.1 grid_interval 怎么选

网格越小越精细，但计算量与障碍数量按面积增长：

```
h     = max(clamp(0.5 × D, 1500, 8000), 3 × grid_interval)
cols  = ceil((经度跨度 × 111320 × cos(纬度) + 2h) / grid_interval)
rows  = ceil((纬度跨度 × 111320 + 2h) / grid_interval)
网格数 ≈ rows × cols
```

| 场景 | 建议值 | 说明 |
| --- | --- | --- |
| 城市周边、十公里级 | `50 ~ 100` | 默认值 50，响应通常在数秒内 |
| 山地、峡谷等起伏剧烈 | `20 ~ 50` | 能识别更细的山脊与沟谷 |
| 大范围踏勘、几十公里 | `200 ~ 500` | 减少网格数量，结果更粗略 |
| 小范围精查（数公里内） | `10 ~ 20` | 注意网格上限，可能返回 400 |

网格总数上限为 **500000**，超限直接返回 400，不会进入计算。单次计算超时上限为 **60000 ms**。

### 4.2 max_slope 怎么选

| 通行对象 | 建议阈值 |
| --- | --- |
| 常规越野车 | `15 ~ 20` |
| 硬派越野 / 履带车 | `25 ~ 30` |
| 徒步 / 山地作业 | `30 ~ 40` |
| 快速连通性判断 | `45 ~ 60` |

阈值过小时，山地示例可能只剩极少数连通网格，容易出现“无可行路径”；此时应优先提高阈值，而不是继续缩小网格。

### 4.3 常见现象

| 现象 | 原因与处理 |
| --- | --- |
| 路径是两点直连（2 个点） | 直线方向无坡度超限网格，属正常结果；可减小 `grid_interval` 观察细节 |
| `summary.max_slope` 大于 `max_slope` | 两者尺度不同，见 2.7 节 |
| 路径明显绕行 | 直线方向存在禁行地表（水体/湿地等）或慢速地表，A* 选择了耗时更短的路线 |
| 返回 400 网格数量超限 | 增大 `grid_interval` 或缩短起终点距离 |
| 返回空路径 | 提高 `max_slope`、增大 `grid_interval`，或更换起终点 |
| 障碍区域覆盖大片区域 | 该区域地形普遍陡峭、存在大面积水体/湿地，或阈值设置过低 |

## 5. 演示页面说明

页面地址：`http://localhost:8082/gr/gr-cesium-test.html`，选择「越野路径」标签页。

### 5.1 控件

| 控件 | 默认值 | 说明 |
| --- | --- | --- |
| 网格间距 | `300` | 对应请求参数 `grid_interval`，修改后在已有起终点时自动重算 |
| 最大坡度 | `20` | 对应请求参数 `max_slope`，单位度，修改后自动重算 |
| 交通工具 | `越野车` | 对应请求参数 `vehicle`，决定基准速度，影响路径选择与预计耗时，修改后自动重算 |
| 最大涉水 | `0.5` | 对应请求参数 `maximum_ford_depth`，切换车型时带出默认值，修改后自动重算 |
| 障碍显示 | 勾选 | 仅切换障碍面可见性，不触发重算 |
| 水深显示 | 勾选 | 仅切换各连续水域最深点的地图标注，不触发重算 |
| 地形起伏 | `2x` | 三维地形垂直夸张系数，范围 `1 ~ 5x`，1x 为真实比例 |
| 取消 | — | 中止当前计算（AbortController），计算过程中显示已等待秒数 |

### 5.2 结果面板

- 第一行：路径长度与预计耗时。
- 第二行：交通工具、路径点数、网格间距、坡度阈值。
- 第三行：剖面最大/平均坡度、累计爬升、累计下降。
- 第四行：障碍网格数量。
- 第五行：沿途地表构成（如「林地 3.82 km ×0.6」）与绕开的禁行地表统计。
- 第六行：地形时间线，逐段显示「起止时间 · 地形 · 里程 · 实际速度（折减系数）」。
- 下方：高程剖面图；剖面按 `surface_timeline` 的地表类型分段着色，地形切换处用虚线分隔，图下方给出对应配色图例。

### 5.3 高程剖面联动

鼠标在剖面图上移动时：

- 剖面图显示对应位置的竖向指示线与高亮点；
- 文本提示当前位置的累计距离与海拔；
- 三维地球上同步显示该采样点的高程标记与数值。

### 5.4 结果导出

| 按钮 | 格式 | 说明 |
| --- | --- | --- |
| 下载 GPX | `.gpx` | 轨迹点来自高程剖面，含 `<ele>` 高程值 |
| 下载 GeoJSON | `.geojson` | `FeatureCollection`，属性包含参数、统计信息与高程摘要 |

::: tip 坐标说明
接口与导出文件均使用 **WGS84** 原始坐标。页面上的「高德 GCJ-02 与 WGS84 互转」开关只影响地图显示与点击选点，不会改变请求与导出数据。
:::

## 6. 性能与限制

### 6.1 性能特征

- 主要开销在网格高程采样（每格 12 次 `getEle`），SRTM 瓦片命中缓存后单次请求通常在数百毫秒级。
- 相邻障碍网格使用 JTS 并集合并，避免返回上千个细小多边形。
- 请求处理在服务端 **串行执行**：SRTM 高程数据源在创建瓦片时不是线程安全的，并发访问同一瓦片会抛 `DataAccess ... has already been created`。前端通过 AbortController 取消旧请求，可减少排队。

### 6.2 已知限制

- 仅支持起点与终点两个坐标，不支持途经点、多点路径。
- 通行判定为坡度 + WorldCover 地表覆盖；未配置 WorldCover 数据时只依据坡度，不区分水体、建筑等。
- 水深参与 A* 硬判定：超过最大涉水深度关闭网格，未超限则按涉水速度折减。
- GEBCO 水深适合近海态势判读，不能替代实测河道断面、潮汐、降雨或工程水深资料。
- 障碍区域表示“坡度超限或地表禁行网格”，不是“绝对不可通行”的权威结论。
- 结果不含转向指令、路段属性、时间依赖等 Directions 端点具备的信息。
- 地表覆盖按网格中心点采样，网格边界处可能与真实地物存在偏差；`grid_interval` 越小偏差越小。
- 网格分辨率决定地形细节上限；`grid_interval` 越大，越可能漏掉窄山脊、冲沟等局部地形。

## 7. 服务端配置

### 7.1 高程数据源

越野路径不要求路网图包含高程：

1. 若已加载的路网图带高程（3D 图），直接复用其 `ElevationProvider`；
2. 否则按 `ors.engine.elevation` 配置创建独立的 SRTM 数据源并缓存复用。

相关配置示例（`gr-config.yml`）：

```yaml
ors:
  engine:
    elevation:
      cache_path: ./elevation_cache
      data_access: MMAP
```

### 7.2 地表覆盖数据

越野路径复用同一份 ESA WorldCover 裁剪栅格：类别 PNG（像素值即类别代码）与描述 bbox、宽高的 JSON。

```yaml
ors:
  offroad:
    worldcover_image: ./worldcover/worldcover-taipei.png
    worldcover_meta: ./worldcover/worldcover-taipei.json
```

- 两项均留空或文件不存在时，不启用地表覆盖约束，仅按坡度判定。
- 栅格在服务启动时一次性读入内存，越野路径按网格中心点查询，不访问外网。
- 元数据中的 `bbox` 必须与图片裁剪范围一致，否则禁行与折减位置会整体偏移。

### 7.3 水深数据

水深栅格为 16 位灰度 PNG，像元值通过 `depth = raw * depth_scale + depth_offset` 换算为米，`0` 表示无水深数据。

```yaml
ors:
  offroad:
    water_depth_image: ./bathymetry/gebco-taiwan.png
    water_depth_meta: ./bathymetry/gebco-taiwan.json
```

元数据示例：

```json
{
  "bbox": [118.15, 21.8, 122.1, 26.4],
  "depth_scale": 0.1,
  "depth_offset": 0,
  "nodata_value": 0,
  "resolution_m": 423.4,
  "source": "GEBCO 2026 Grid",
  "vertical_datum": "Mean sea level",
  "note": "GEBCO is a 15 arc-second offshore bathymetry grid."
}
```

仓库内附 `scripts/build_water_depth_raster.py`，可将 GEBCO ESRI ASCII 子集转换为该格式。高精度内河数据可按相同元数据格式直接替换。

### 7.4 内部保护参数

`OffRoader` 还支持两个未在 REST 层暴露的 hint，仅供内部调用或后续扩展使用：

| Hint | 默认值 | 说明 |
| --- | --- | --- |
| `max_cells` | `500000` | 单次请求允许的最大网格数量 |
| `timeout_ms` | `60000` | 单次请求的计算超时时间 |

### 7.5 启动示例

```bash
java -jar gr-api/target/ors.jar \
  --logging.file.name=./logs/ors-app.log \
  --ors.engine.graphs_data_access=RAM_STORE
```

### 7.6 军车测试数据地图

测试数据目录默认为 `./data/military-offroad`，可通过 `ors.offroad.military_test_data_path` 修改。服务提供只读接口：

- `GET /offroad/test-dataset/manifest`
- `GET /offroad/test-dataset/preview/layer_catalog.json`
- `GET /offroad/test-dataset/**`

测试页 `gr-cesium-test.html` 的「军车测试层」标签页会加载这些接口，展示 SRTM、WorldCover、GEBCO、OSM、合成栅格、道路、禁行区和检查点。

## 8. 相关代码

| 位置 | 作用 |
| --- | --- |
| `gr-api/src/main/java/org/heigit/geovisroute/api/controllers/OffRoadAPI.java` | REST 入口、参数校验、统计与高程剖面 |
| `gr-engine/src/main/java/com/graphhopper/offroad/OffRoader.java` | 走廊构造、网格生成、A*、路径平滑、障碍合并 |
| `gr-engine/src/main/java/com/graphhopper/offroad/OffRoadGrid.java` | 网格数据模型（坡度、坡度衰减、地表类型与折减系数） |
| `gr-engine/src/main/java/com/graphhopper/offroad/WorldCoverProvider.java` | ESA WorldCover 栅格读取：禁行类别与地表速度折减 |
| `gr-engine/src/main/java/com/graphhopper/offroad/RasterWaterDepthProvider.java` | 离线水深栅格读取与米制换算 |
| `gr-engine/src/main/java/com/graphhopper/offroad/util/GeoUtils.java` | 距离计算与网格坡度计算 |
| `gr-engine/src/main/java/com/graphhopper/offroad/util/GeoBounds.java` | 边界归一化与按距离扩展 |
| `gr-engine/src/main/java/com/graphhopper/OffRoadResponse.java` | 响应载体 |
| `gr-api/src/main/resources/static/gr-cesium-test.html` | 演示页面（越野路径标签页） |
