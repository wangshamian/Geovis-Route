# 军车越野测试数据

仓库内提供了一套用于 `/offroad` 和 `/hybrid` 的军车限制测试数据：

```text
data/military-offroad/
```

测试范围约为 `121.50,25.05 ~ 121.75,25.25`，覆盖台北西北海岸、山地和城市边缘。通过 [manifest.json](../../data/military-offroad/manifest.json) 记录数据来源、许可、因素覆盖、文件大小和 SHA-256。

## 数据构成

| 影响因素 | 数据来源 | 类型 | 当前状态 |
| --- | --- | --- | --- |
| 高程 | NASA SRTM 3 角秒 | 开源派生 | 已接入 |
| 纵坡 | SRTM 派生 | 开源派生 | 已接入 |
| 横坡 | SRTM 东向/北向梯度 | 开源派生 | 数据可用，provider 待接入 |
| 地表类型 | ESA WorldCover 2021 | 开源 | 已接入 |
| 近岸水深 | GEBCO 2026 | 开源 | 已接入 |
| 内河/涉水点水深 | 合成栅格 | 合成 | 可配置为水深 provider |
| 军事设施、桥梁、涉水、限高 | OpenStreetMap | 开源 | OSM 抽取和混合路由可测试 |
| 军车桥载、轴荷、坡度和专用道路边界 | 合成道路目录 | 合成 | 可做控制实验 |
| 地面承载力 | SoilGrids 代理 + 合成承载力 | 开源代理 + 合成 | provider 待接入 |
| 障碍净空 | 合成栅格 | 合成 | provider 待接入 |
| 任务禁区、检查点 | 合成 GeoJSON | 合成 | 禁行区已可测试 |

## OSM 实际覆盖情况

当前测试范围共抽取 3455 条相关 OSM 要素，其中：

- 桥梁 396 条。
- `maxheight` 153 条。
- `maxweight` 8 条。
- `military=*` 32 条。
- `ford=*` 16 条。
- `maxwidth`、`maxaxleload`、`maxgradient`、`maxforddepth`、`maxbridgeload` 均为 0 条。

因此，真实道路数据适合验证常见桥梁、净高和军事设施；军车桥载、轴荷、专用道路等属性必须通过合成样例补充。

## 动态涉水 GeoTIFF

`data/military-offroad/water/taipei-military-test/` 提供正式动态涉水模型的测试夹具：

- 河床高程、水面高程、流速、河床承载力、软化程度、水位上涨速度和置信度均为独立 `Float32` GeoTIFF。
- 运行时不使用预计算水深作为主数据，而是计算 `water_surface - bed_elevation`。
- 图层共享网格，并记录垂直基准、转换偏移和 SHA-256。
- 场景支持 `normal`、`flood`、`high-flow`、`soft-bed` 和 `rising-water`。
- 矢量设施覆盖普通/深水/高流速/软河床/超长/涨水/陡坡 ford，以及窄涵洞、低净高桥和低承载桥。

`data/military-offroad/water/taiwan-dynamic-water/` 将覆盖扩展到 `118.15E~122.10E, 21.80N~26.40N`，包括台湾本岛、澎湖、金门、马祖、绿岛和兰屿。该模型使用 GEBCO 近岸测深和 WorldCover 水体范围，约 442 米网格；内河流速、承载力、软化和涨水字段仍为全台合成测试层。

生成命令：

```bash
python scripts/generate_dynamic_water_test_data.py
python scripts/generate_taiwan_dynamic_water.py
python scripts/generate_military_offroad_test_data.py --skip-network
```

## 合成场景

`data/military-offroad/synthetic/military_roads.geojson` 包含：

- 20 t 和 60 t 桥梁。
- 0.5 m 和 1.8 m 涉水点。
- `access=military` 军管道路。
- 2.8 m 低净空隧道。
- 30% 陡坡公路。

`data/military-offroad/scenarios/scenarios.json` 包含轮式、履带、后勤三类军车的纯越野和混合路由请求样例。

## 地图测试页

启动完整 ORS 服务后访问：

```text
http://localhost:8082/gr/gr-cesium-test.html
```

切换到「军车测试层」标签页，可开关全部开源和合成图层、调整透明度、飞到测试区，并点击矢量要素查看属性。

只预览测试地图层、不启动路由引擎：

```bash
python scripts/serve_military_test_map.py --port 8090
```

访问 `http://127.0.0.1:8090/gr/gr-cesium-test.html`。

## 重新生成

```bash
python scripts/generate_military_offroad_test_data.py
```

离线复用已有 OSM 和 SoilGrids 文件：

```bash
python scripts/generate_military_offroad_test_data.py --skip-network
```

## 数据边界

- SRTM 约 90 m 网格，仅适合通行筛查。
- OSM 是众包数据，不能保证军车属性完整或实时。
- SoilGrids 是土壤质地和容重代理，不是车辆接地压力或工程承载力。
- GEBCO 近海水深不能代替内河实测水深。
- 合成层在元数据中明确标记 `synthetic=true`，不得转写为实测数据。
