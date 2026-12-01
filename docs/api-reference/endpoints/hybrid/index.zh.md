# 军车公路与越野混合路由（Hybrid Routing）

`POST /hybrid` 在 `driving-military` 路网与地形网格之间联合寻路：公路段按路网速度行驶，并使用军车车身限制和军车测试层水体 GeoTIFF 判断涉水通过性；越野段按坡度、地表、水深和军车类型计算速度。

## 1. 请求

```json
{
  "coordinates": [
    [121.517089, 25.047764],
    [121.572668, 25.026994]
  ],
  "grid_interval": 50,
  "max_slope": 20,
  "vehicle": "military-hybrid",
  "profile": "driving-military",
  "military_type": "logistics",
  "strategy": "road",
  "offroad_speed_kmh": 15,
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

### 1.1 军车类型

| `military_type` | 越野基准速度 | 默认最大爬坡 | 默认最大涉水 |
| --- | ---: | ---: | ---: |
| `wheeled` | 30 km/h | 36.4% | 0.8 m |
| `tracked` | 20 km/h | 57.7% | 1.0 m |
| `logistics` | 15 km/h | 26.8% | 0.5 m |

### 1.2 物理限制

`restrictions` 字段与 `/offroad` 共用，详见[越野路径](../offroad/index.zh.md)。

公路网格必须依次通过：

1. 基础通行权与方向检查。
2. 限高、限宽、限长、限重和轴荷检查。
3. 公路坡度、涉水深度和桥梁承载检查。
4. 危险品与军车限制检查。

同一网格存在多条公路时，选择满足全部限制后速度最高的道路。

启用 `water_model` 后，公路边还会沿真实道路几何采样军车测试层水体 GeoTIFF。
浅水满足车辆最大涉水深度、流速、河床承载、软化和水位上涨限制时，公路段可以涉水通过；
超过车辆能力时，该道路边会被标记为受限道路。
桥梁和隧道不把桥下水面误判为涉水，但仍会检查涉水设施矢量中的净宽、净高和桥梁承载。

### 1.3 任务限制

| 字段 | 说明 |
| --- | --- |
| `max_offroad_ratio` | 最大越野里程比例，`0 ~ 1` |
| `max_mode_switches` | 最大公路/越野切换次数 |
| `allow_offroad_bypass` | 是否允许从越野绕过被军车限制拒绝的道路；默认 `false` |

当越野比例或切换次数超过上限时，服务会先提高越野段和切换代价重新搜索。三次搜索后仍不满足时返回空路径，并通过 `constraint_violations` 说明原因。

`allow_offroad_bypass=false` 会关闭被限制道路所在的网格，避免直接把受限道路当作普通越野面使用；它不是对桥梁或隧道周边的绝对军事封控。需要禁止区域性绕行时，应同时配置 `avoid_polygons`。

## 2. 策略

| `strategy` | 行为 |
| --- | --- |
| `time` | 最小化真实通行时间 |
| `road` | 增加越野段代价，优先使用公路 |
| `conceal` | 增加公路段代价，优先选择越野 |

任务约束均为硬约束，策略只影响硬约束可行范围内的路径偏好。

## 3. 响应

主要字段：

| 字段 | 说明 |
| --- | --- |
| `segments` | 公路/越野连续分段，包含里程、耗时、道路名、坡度、方向和切换原因 |
| `summary.road_distance` | 公路里程 |
| `summary.offroad_distance` | 越野里程 |
| `summary.offroad_ratio` | 越野比例百分比 |
| `summary.mode_switches` | 实际切换次数 |
| `summary.blocked_road_cells` | 因军车限制关闭的道路网格数量 |
| `summary.blocked_surfaces` | 地形与通过性拒绝原因统计 |
| `constraints` | 本次实际生效的限制 |
| `warnings` | 横坡、地面承载力等数据不完整提示 |
| `constraint_violations` | 任务约束未满足时的说明 |

## 4. 数据缺失

- `data_policy=block`：关键数据缺失时不进入该网格。
- `data_policy=warn`：返回警告；对于 WorldCover 判定为水体的网格，缺少水深证据时仍禁止通行。
- `max_lateral_slope` 和 `min_ground_bearing_kpa` 当前若没有对应栅格数据，会作为约束记录并返回警告，不应视为已完成硬校验。
