# 路网版本管理（Road Networks）

路网版本管理把自定义路网来源保存为不可变版本，并提供校验、发布、激活和回滚能力。建图时可以通过 `managed_network_id` 引用当前激活版本，不再直接依赖一个会被覆盖的源文件。

服务端创建版本时，`sources[].file` 可以指向 GeoPackage、Shapefile、GeoJSON 或由节点表和边表组成的 CSV。浏览器 multipart 上传端点仍以 GeoJSON 为主要场景。

::: warning 发布不等于重建图
发布或激活只切换路网源版本，并返回 `requires_graph_rebuild: true`。GraphHopper 图需要在下一次建图时读取激活版本，完成后才会体现在路由结果中。
:::

## 0. 管理页面

服务启动后访问：

```text
http://localhost:8082/gr/road-network-manager.html
```

页面中的「建图数据源」页签可以直接管理 OSM、Shapefile、GeoJSON、GeoPackage 和 CSV，并触发整图重建；接口说明见[建图数据源管理](../build-sources/index.zh.md)。

页面支持新建路网、上传多个 GeoJSON 来源、地图预览、校验、发布、激活、回滚和查看校验问题。

## 1. 版本状态

| 状态 | 说明 |
| --- | --- |
| `DRAFT` | 已创建，但校验失败，不能发布 |
| `READY` | 校验通过，可以发布 |
| `PUBLISHED` | 已审核发布，可以被激活或回滚使用 |

版本目录中的 GeoJSON 在创建时复制并计算 SHA-256，后续修改原始文件不会改变已创建版本。

## 2. 创建版本

`sources[].file` 是服务端可访问的文件路径。创建接口会立即执行几何、坐标、模式和限制值校验。

```bash
curl -X POST "http://localhost:8082/gr/road-networks/driving-hgv/versions" \
  -H "Content-Type: application/json" \
  -d '{
    "description": "园区新增道路与限高更新",
    "sources": [
      {
        "file": "./data/park-roads.geojson",
        "mode": "add",
        "snap_radius": 40,
        "tags": {
          "highway": "service",
          "access": "private"
        }
      },
      {
        "file": "./data/bridge-restrictions.geojson",
        "mode": "overlay",
        "match_tolerance": 20,
        "overlay_tags": ["maxheight", "maxweight"],
        "match_strategy": "geometry",
        "min_match_coverage": 0.8,
        "on_unmatched": "warn",
        "on_ambiguous": "all",
        "missing_value_policy": "keep"
      }
    ]
  }'
```

如果新增来源可能包含与原始道路相同的稳定 ID 或几何，不希望生成平行边，可以在 `add` 模式中启用冲突覆盖：

```json
{
  "file": "./data/road-updates.geojson",
  "mode": "add",
  "existing_road_strategy": "overlay",
  "match_strategy": "geometry",
  "match_tolerance": 20,
  "min_match_coverage": 0.8,
  "on_ambiguous": "all",
  "missing_value_policy": "keep",
  "overlay_tags": ["maxheight", "maxwidth", "maxweight"]
}
```

默认按几何查找已有道路；命中后覆盖指定字段，未命中时按新道路加入。若显式设置 `match_strategy=stable_id_then_geometry`，则会先尝试稳定 ID，再回退到几何。默认值 `append` 保持原行为，即始终新增道路。

成功时返回 `202 Accepted` 和版本清单。重点关注：

- `status`：`READY` 或 `DRAFT`
- `validation.error_count`、`validation.warning_count`
- `sources[].sha256`
- `versions[].requires_graph_rebuild`

浏览器页面会调用文件上传接口：

```text
POST /gr/road-networks/{networkId}/versions/upload
```

该接口使用 `multipart/form-data`，`metadata` 部分为版本 JSON，`files` 部分为 GeoJSON 文件；`metadata.sources[].file` 对应上传文件名。

## 3. 查询与校验

```bash
curl "http://localhost:8082/gr/road-networks"
curl "http://localhost:8082/gr/road-networks/driving-hgv/versions"
curl "http://localhost:8082/gr/road-networks/driving-hgv/versions/<version_id>"

curl -X POST \
  "http://localhost:8082/gr/road-networks/driving-hgv/versions/<version_id>/validate"
```

已发布版本不可重新校验，需要创建新版本。

## 4. 发布与激活

```bash
curl -X POST \
  "http://localhost:8082/gr/road-networks/driving-hgv/versions/<version_id>/publish"
```

`publish` 默认同时激活该版本。如果只需要发布、不切换当前版本：

```bash
curl -X POST \
  "http://localhost:8082/gr/road-networks/driving-hgv/versions/<version_id>/publish?activate=false"
```

回滚到任意已发布版本：

```bash
curl -X POST \
  "http://localhost:8082/gr/road-networks/driving-hgv/versions/<old_version_id>/activate"
```

查询当前激活版本及其实际建图来源：

```bash
curl "http://localhost:8082/gr/road-networks/driving-hgv/active"
curl "http://localhost:8082/gr/road-networks/driving-hgv/active/sources"
```

## 5. 建图接入

在 profile 的 `custom_roads` 中引用路网名称：

```yaml
ors:
  engine:
    profile_default:
      build:
        custom_roads:
          replay_storage: false
          managed_network_id: driving-hgv
          managed_store_dir: ./road-networks
```

建图时会读取 `driving-hgv` 的激活版本，并按清单中的顺序导入所有来源。配置仍可同时保留普通 `sources`，但需要注意导入顺序。

## 6. 存储结构

默认根目录为 `./road-networks`，可以通过 `ors.engine.road_network_store_dir` 修改：

```text
road-networks/
└── networks/
    └── driving-hgv/
        ├── active-version
        └── versions/
            └── <version_id>/
                ├── manifest.json
                └── sources/
                    ├── 001.geojson
                    └── 002.geojson
```

发布和回滚只原子更新 `active-version` 指针，不复制或覆盖已发布的 GeoJSON。
