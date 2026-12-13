# TerritorialCore

现代 **Paper 1.21.x / Folia** 领地核心插件，灵感参考 MineBBS 热门领地核心玩法，采用双适配器架构同时支持 **Dominion** 与 **Residence**，彻底告别繁琐的两点圈地与记忆复杂领地指令。

## 核心特性

- **Paper 1.21.x + Folia 多线程兼容**：全链路封装 `RegionScheduler` / `EntityScheduler` / `GlobalRegionScheduler` / `AsyncScheduler`，声明 `folia-supported: true`。
- **Dominion & Residence 双领地适配**：通过 `TerritoryProvider` 抽象层自动检测，优先使用原生支持 Folia 的 Dominion，也可在 `config.yml` 手动切换。
- **多阶核心一键建地**：放置核心方块即刻创建领地，支持无视 Y 轴（全高度）或自定义三维尺寸、领地重名预判、默认 Flags、禁用世界、`DisableRange` 坐标盒禁放区、数量上限与分阶位动作脚本。
- **实时粒子范围预览**：手持核心自动显示拟建领地边界粒子（绿色正常 / 火焰冲突），管理面板也可一键高亮当前领地外框。
- **核心全生命周期**：
  - **右键管理 GUI**：信息概览、领地传送、边界高亮、全息开关、快捷 Flags 面板、原生管理菜单联动、二次确认回收。
  - **原位升阶扩容**：在 GUI 内支付差价，原地扩大领地范围并自动校验周边领地冲突，失败自动退款。
  - **领地内移动核心**：保留领地与成员配置，自由将核心方块迁至领地内其他位置。
  - **左键挖掘确认与回收退款**：防爆炸/防活塞推动保护、可配置二次确认倒计时、指定拆除工具、按比例退款与防缩地刷币机制。
  - **补充核心**：为玩家已拥有但无核心方块的旧领地补放核心接管管理。
- **内置多货币核心商店**：支持 **Vault 金币**、**PlayerPoints 点券**、**经验值**、**经验等级** 与免费模式。
- **悬浮全息与自定义贴图**：
  - 零依赖 Paper 原生 `TextDisplay` 悬浮全息 + 软兼容 **DecentHolograms** + **PlaceholderAPI**。
  - 物品与方块外观支持原版方块、`CustomModelData`、自定义头颅 Base64，以及软兼容 **ItemsAdder** 与 **CraftEngine**。
- **100% 中文注释配置**：拆分为 `config.yml`、`cores.yml`、`gui.yml`、`messages.yml`，同时支持 **MiniMessage** 渐变与传统 `&` / `&#RRGGBB` 色码混写。

## 指令与权限

| 指令 | 说明 | 权限 |
| --- | --- | --- |
| `/tcore shop` | 打开领地核心商店 | `territorialcore.shop` |
| `/tcore list` | 打开我的领地核心列表 GUI | `territorialcore.use` |
| `/tcore tp [领地名]` | 传送至自己的核心领地 | `territorialcore.use` |
| `/tcore info` | 查看准星或所在领地核心信息 | `territorialcore.use` |
| `/tcore move cancel` | 取消移动核心模式 | `territorialcore.use` |
| `/tcore give <玩家> <阶位ID\|supplement> [数量]` | 管理员发放领地核心或补充核心 | `territorialcore.give` |
| `/tcore reload` | 热重载配置、全息与粒子任务 | `territorialcore.reload` |

更多权限节点：
- `territorialcore.admin`：管理员全部权限
- `territorialcore.break.other`：允许破坏与管理他人核心
- `territorialcore.place.ignore`：放置核心时跳过禁放区、禁用世界与上限校验
- `territorialcore.put.ignore`：补放核心时忽略领地主人限制

## 构建方式

本项目通过 GitHub Actions 在云端自动执行 JDK 21 + Gradle 构建与单元测试，也可本地运行：

```bash
./gradlew clean test build
```

构建产物位于 `build/libs/TerritorialCore-<version>.jar`。
