# TerritorialCore 自定义方块与贴图资源包（全家桶）

本目录包含 4 套原创 16×16 像素贴图与 3D 立体核心模型：
- `territorialcore:core_tier1` — 一阶翡翠符文核心
- `territorialcore:core_tier2` — 二阶海蓝星核
- `territorialcore:core_tier3` — 三阶鎏金太阳核心
- `territorialcore:core_supplement` — 补充紫晶棱柱核心

## 使用方式（三选一）

### 1. 零前置原生方案（推荐，Paper 1.21.4 ~ 1.21.11+ 直接生效）
- 直接使用打包好的 `packs/TerritorialCore-ResourcePack.zip`：
  - **本地测试**：复制到你的 Minecraft 客户端 `resourcepacks/` 目录并在游戏内启用。
  - **正式服下发**：上传至你的资源包直链并配置在 `server.properties` 的 `resource-pack=` 字段。
- 插件默认开启 `item-model` + `display-overlay: true`，放置后自动用原版 `ItemDisplay` 1:1 渲染自定义 3D 核心模型，完全摆脱原版方块贴图！

### 2. CraftEngine 方案
- 复制 `packs/craftengine/territorialcore` 到 `plugins/CraftEngine/resources/territorialcore` 并 `/ce reload`。
- 在 `cores.yml` 中将对应阶位的 `craftengine-id` 改为 `territorialcore:core_tier1` 等。

### 3. ItemsAdder 方案
- 复制 `packs/itemsadder/contents/territorialcore` 到 `plugins/ItemsAdder/contents/territorialcore` 并 `/iazip`。
- 在 `cores.yml` 中将对应阶位的 `itemsadder-id` 改为 `territorialcore:core_tier1` 等。
