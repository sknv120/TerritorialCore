package dev.territorialcore.gui;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CurrencyType;
import dev.territorialcore.config.ExpandFormulaMode;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.service.CoreService;
import dev.territorialcore.storage.CoreRepository;
import dev.territorialcore.territory.TerritoryInfo;
import dev.territorialcore.territory.TerritoryProvider;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 领地核心交互 GUI 管理器：
 * 包含核心商店、领地核心管理主面板、快捷 Flags 面板、我的核心列表以及升阶/回收二次确认界面。
 */
public final class GuiManager implements Listener {

    private enum MenuType {
        SHOP,
        MANAGE,
        FLAGS,
        MY_CORES,
        CONFIRM_UPGRADE,
        CONFIRM_RECYCLE
    }

    private static final class MenuHolder implements InventoryHolder {
        private final MenuType type;
        private final UUID coreId;
        private final Map<Integer, Runnable> clickActions = new HashMap<>();
        private final Map<Integer, java.util.function.Consumer<ClickType>> typedActions = new HashMap<>();
        private Inventory inventory;

        private MenuHolder(@NotNull MenuType type, @Nullable UUID coreId) {
            this.type = type;
            this.coreId = coreId;
        }

        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }

        void setInventory(@NotNull Inventory inventory) {
            this.inventory = inventory;
        }

        void onClick(int slot, @NotNull Runnable action) {
            clickActions.put(slot, action);
        }

        void onClickType(int slot, @NotNull java.util.function.Consumer<ClickType> action) {
            typedActions.put(slot, action);
        }
    }

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final EconomyService economyService;
    private final CoreItemService itemService;
    private final CoreRepository repository;
    private final CoreService coreService;
    private final PlatformScheduler scheduler;

    public GuiManager(
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull EconomyService economyService,
            @NotNull CoreItemService itemService,
            @NotNull CoreRepository repository,
            @NotNull CoreService coreService,
            @NotNull PlatformScheduler scheduler
    ) {
        this.configManager = configManager;
        this.messageService = messageService;
        this.economyService = economyService;
        this.itemService = itemService;
        this.repository = repository;
        this.coreService = coreService;
        this.scheduler = scheduler;
    }

    // =========================================================================
    // 1. 核心商店 GUI
    // =========================================================================

    public void openShopMenu(@NotNull Player player) {
        YamlConfiguration gui = configManager.getGuiConfig();
        String title = gui.getString("shop.title", "<gradient:#38bdf8:#6366f1><bold>领地核心商店</bold></gradient>");
        int rows = Math.max(3, Math.min(6, gui.getInt("shop.rows", 3)));
        int size = rows * 9;

        MenuHolder holder = new MenuHolder(MenuType.SHOP, null);
        Inventory inv = Bukkit.createInventory(holder, size, messageService.parse(player, title, Map.of()));
        holder.setInventory(inv);
        fillBorder(inv, gui.getString("common.border-material", "GRAY_STAINED_GLASS_PANE"));

        int autoSlot = 10;
        for (CoreTier tier : configManager.getAllTiers()) {
            if (!tier.showInShop()) continue;
            int slot = tier.shopSlot() >= 0 && tier.shopSlot() < size ? tier.shopSlot() : findNextInnerSlot(inv, autoSlot);
            autoSlot = slot + 1;
            if (slot < 0 || slot >= size) continue;

            ItemStack icon = itemService.createTierCoreItem(tier, tier.currency(), tier.price(), player);
            ItemMeta meta = icon.getItemMeta();
            if (meta != null) {
                List<String> extra = new ArrayList<>();
                extra.add("&8&m------------------------");
                extra.add("&7范围大小: &b" + tier.formatSize());
                extra.add("&7购买价格: &e" + economyService.formatPrice(tier.currency(), tier.price()));
                extra.add("&7当前余额: &a" + economyService.formatBalance(tier.currency(), economyService.getBalance(player, tier.currency())));
                if (tier.moneyBack()) {
                    extra.add("&7拆除退款: &a" + (int) Math.round(tier.refundRatio() * 100) + "%");
                }
                extra.add("");
                extra.add("<gradient:#22c55e:#4ade80>▶ 点击立即购买</gradient>");
                List<net.kyori.adventure.text.Component> lore = meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
                lore.addAll(messageService.parseList(player, extra, Map.of()));
                meta.lore(lore);
                icon.setItemMeta(meta);
            }
            inv.setItem(slot, icon);
            holder.onClick(slot, () -> {
                if (coreService.purchaseCore(player, tier)) {
                    openShopMenu(player);
                }
            });
        }

        // 底部我的领地列表快捷按钮
        int myCoresSlot = size - 5;
        inv.setItem(myCoresSlot, makeButton(player, Material.COMPASS,
                "<gradient:#38bdf8:#818cf8>我的领地核心</gradient>",
                List.of("&7点击查看你已放置的全部领地核心", "&7当前数量: &b" + repository.countByOwner(player.getUniqueId()))));
        holder.onClick(myCoresSlot, () -> openMyCoresMenu(player));

        scheduler.runAtEntity(player, () -> player.openInventory(inv));
    }

    // =========================================================================
    // 2. 领地核心管理主面板
    // =========================================================================

    public void openManageMenu(@NotNull Player player, @NotNull PlacedCore core) {
        PlacedCore latest = repository.findById(core.getId()).orElse(core);
        CoreTier tier = configManager.getTier(latest.getTierId());
        YamlConfiguration gui = configManager.getGuiConfig();

        Map<String, String> ph = configManager.buildCorePlaceholders(latest, tier);
        String title = gui.getString("manage.title", "<gradient:#38bdf8:#818cf8>领地核心管理</gradient> &8| &f%territory%");
        MenuHolder holder = new MenuHolder(MenuType.MANAGE, latest.getId());
        Inventory inv = Bukkit.createInventory(holder, 45, messageService.parse(player, title, ph));
        holder.setInventory(inv);
        fillBorder(inv, gui.getString("common.border-material", "BLACK_STAINED_GLASS_PANE"));

        // 顶部中心：信息总览 (slot 4)
        List<String> infoLore = new ArrayList<>();
        infoLore.add("&7领地名称: &f" + latest.getTerritoryName());
        infoLore.add("&7领地主人: &e" + latest.getOwnerName());
        infoLore.add("&7核心阶位: &b" + (tier != null ? tier.displayName() : latest.getTierId()));
        infoLore.add("&7覆盖尺寸: &a" + (tier != null ? tier.formatSize() : "未知"));
        infoLore.add("&7核心坐标: &f" + latest.getWorldName() + " (" + latest.getX() + ", " + latest.getY() + ", " + latest.getZ() + ")");
        infoLore.add("&7底层引擎: &d" + latest.getProviderName());
        infoLore.add("&7悬浮全息: " + (latest.isHologramEnabled() ? "&a已开启" : "&c已关闭"));
        inv.setItem(4, makeButton(player, Material.NETHER_STAR, "<gradient:#facc15:#f97316><bold>领地核心概览</bold></gradient>", infoLore));

        // 第 2 排 (10..16): 常用领地管理项
        // Slot 10: 领地传送 / 设脚下为传送点
        inv.setItem(10, makeButton(player, Material.ENDER_PEARL,
                "&b领地传送 & 传送点",
                List.of("&7快速传送回该领地，或自定义领地传送点", "", "&e▶ 左键立即传送至领地", "&a▶ 右键将当前脚下设为传送点")));
        holder.onClickType(10, clickType -> {
            player.closeInventory();
            if (clickType.isRightClick()) {
                coreService.setTerritoryTpHere(player, latest);
            } else {
                coreService.teleportToCore(player, latest);
            }
        });

        // Slot 11: 范围粒子高亮
        inv.setItem(11, makeButton(player, Material.GLOWSTONE_DUST,
                "&e边界粒子预览",
                List.of("&7使用粒子清晰展示当前领地边界", "&7持续时间: &f" + configManager.getGuiHighlightSeconds() + " 秒", "", "&e▶ 点击开启预览")));
        holder.onClick(11, () -> {
            player.closeInventory();
            coreService.highlightCoreTerritory(player, latest);
        });

        // Slot 12: 悬浮全息开关
        inv.setItem(12, makeButton(player, latest.isHologramEnabled() ? Material.NAME_TAG : Material.PAPER,
                "&d悬浮全息显示",
                List.of("&7当前状态: " + (latest.isHologramEnabled() ? "&a已开启" : "&c已关闭"), "", "&e▶ 点击切换开关")));
        holder.onClick(12, () -> {
            coreService.toggleHologram(player, latest);
            openManageMenu(player, latest);
        });

        // Slot 13: 更改领地名称
        inv.setItem(13, makeButton(player, Material.WRITABLE_BOOK,
                "<gradient:#38bdf8:#a855f7><bold>更改领地名称</bold></gradient>",
                List.of("&7当前名称: &f" + latest.getTerritoryName(), "&7修改后自动同步全息字与核心数据", "", "&e▶ 点击在聊天栏输入新名称")));
        holder.onClick(13, () -> {
            player.closeInventory();
            coreService.beginChatAction(player, latest, CoreService.ChatInputKind.RENAME_TERRITORY);
        });

        // Slot 14: 进出领地欢迎语
        inv.setItem(14, makeButton(player, Material.OAK_SIGN,
                "&6领地进出提示语",
                List.of("&7自定义玩家进入或离开领地时显示的欢迎语", "&7支持色码，输入 clear/清空 可清除", "", "&a▶ 左键修改「进入欢迎语」", "&e▶ 右键修改「离开欢送语」")));
        holder.onClickType(14, clickType -> {
            player.closeInventory();
            coreService.beginChatAction(player, latest,
                    clickType.isRightClick() ? CoreService.ChatInputKind.SET_LEAVE_MESSAGE : CoreService.ChatInputKind.SET_ENTER_MESSAGE);
        });

        // Slot 15: 快捷 Flags 管理
        inv.setItem(15, makeButton(player, Material.COMPARATOR,
                "&6领地权限 Flags",
                List.of("&7快捷切换常用环境/保护权限标志", "&7(怪物/TNT/苦力怕/火焰/PVP/箱子/门)", "", "&e▶ 点击进入权限开关面板")));
        holder.onClick(15, () -> openFlagsMenu(player, latest));

        // Slot 16: 成员信任管理（全面替换原版指令时也100%内置可用）
        List<String> memberLore = new ArrayList<>();
        memberLore.add("&7直接通过核心管理领地信任成员，无需记指令");
        memberLore.add("");
        memberLore.add("&a▶ 左键：添加信任成员");
        memberLore.add("&c▶ 右键：移除成员权限");
        if (!configManager.isCommandOverrideEnabled()) {
            memberLore.add("&8▶ Shift+左键：打开 " + latest.getProviderName() + " 原生菜单");
        }
        inv.setItem(16, makeButton(player, Material.PLAYER_HEAD, "&a领地成员管理", memberLore));
        holder.onClickType(16, clickType -> {
            player.closeInventory();
            if (clickType.isShiftClick() && !configManager.isCommandOverrideEnabled()) {
                String rawCmd = configManager.getNativeManageCommand(latest.getProviderName())
                        .replace("%territory%", latest.getTerritoryName());
                String finalCmd = rawCmd.startsWith("/") ? rawCmd.substring(1) : rawCmd;
                scheduler.runAtEntity(player, () -> player.performCommand(finalCmd));
            } else if (clickType.isRightClick()) {
                coreService.beginChatAction(player, latest, CoreService.ChatInputKind.REMOVE_MEMBER);
            } else {
                coreService.beginChatAction(player, latest, CoreService.ChatInputKind.ADD_MEMBER);
            }
        });

        // 第 3 排 (20..24): 核心空间与成长操作
        // Slot 20: 移动核心
        inv.setItem(20, makeButton(player, Material.PISTON,
                "&3领地内移动核心",
                List.of("&7将核心方块移动到当前领地内的其他位置", "&7领地范围与成员设置均完整保留", "", "&e▶ 点击进入移动模式")));
        holder.onClick(20, () -> {
            player.closeInventory();
            coreService.beginMoveMode(player, latest);
        });

        // Slot 21: 原位升阶核心
        CoreTier nextTier = (tier != null && tier.canUpgrade()) ? configManager.getTier(tier.nextTierId()) : null;
        if (nextTier != null) {
            CurrencyType upCurr = tier.effectiveUpgradeCurrency();
            inv.setItem(21, makeButton(player, Material.ANVIL,
                    "<gradient:#22c55e:#10b981><bold>原位升阶核心</bold></gradient>",
                    List.of(
                            "&7当前阶位: &f" + tier.displayName() + " &8(" + tier.formatSize() + ")",
                            "&7下一阶位: &a" + nextTier.displayName() + " &8(" + nextTier.formatSize() + ")",
                            "&7升阶差价: &e" + economyService.formatPrice(upCurr, tier.upgradePrice()),
                            "",
                            "&a▶ 点击确认升阶并原地扩大领地"
                    )));
            holder.onClick(21, () -> openUpgradeConfirmMenu(player, latest, tier, nextTier));
        } else {
            inv.setItem(21, makeButton(player, Material.BARRIER,
                    "&7已达最高阶位",
                    List.of("&7当前领地核心已经是最高阶位，无法继续升阶。")));
        }

        // Slot 22: 自定义方向扩展
        if (configManager.isCustomExpandEnabled()) {
            double totalMult = configManager.getCustomExpandGlobalMultiplier() * (tier != null ? tier.expandMultiplier() : 1.0);
            String formulaText = configManager.getCustomExpandFormula() == ExpandFormulaMode.PER_AREA
                    ? "新增面积 × 单价 × 倍率"
                    : "延伸格数 × 单价 × 倍率";
            int maxOp = configManager.getCustomExpandMaxBlocksPerOp();
            String rangeLabel = maxOp > 0
                    ? configManager.getCustomExpandMinBlocks() + "~" + maxOp + " 格"
                    : "≥" + configManager.getCustomExpandMinBlocks() + " 格 (不限上限)";
            inv.setItem(22, makeButton(player, Material.SPYGLASS,
                    "<gradient:#06b6d4:#3b82f6><bold>自定义方向扩展</bold></gradient>",
                    List.of(
                            "&7点击后在聊天栏输入延伸格数 (&f" + rangeLabel + "&7)",
                            "&7随后倒计时 &e" + configManager.getCustomExpandCountdownSeconds() + " 秒&7，面朝哪个方向就往哪延伸！",
                            "&8&m------------------------",
                            "&7计费模式: &f" + formulaText,
                            "&7基础单价: &e" + economyService.formatPrice(configManager.getCustomExpandCurrency(), configManager.getCustomExpandBasePrice()),
                            "&7综合倍率: &b×" + String.format(java.util.Locale.ROOT, "%.2f", totalMult),
                            "",
                            "&b▶ 点击开始自定义方向扩展"
                    )));
            holder.onClick(22, () -> {
                player.closeInventory();
                coreService.beginCustomExpand(player, latest);
            });
        }

        // Slot 24: 回收/拆除领地核心
        List<String> recycleLore = new ArrayList<>();
        recycleLore.add("&c拆除核心并同步删除绑定领地");
        if (tier != null) {
            if (tier.moneyBack() && latest.getPaidAmount() > 0 && tier.refundRatio() > 0) {
                CurrencyType curr = CurrencyType.fromString(latest.getPaidCurrency());
                double refund = latest.getPaidAmount() * tier.refundRatio();
                recycleLore.add("&7预计退款: &e" + economyService.formatBalance(curr, refund));
            }
            if (tier.returnItemOnRecycle()) {
                recycleLore.add("&7返还物品: &b" + tier.displayName());
            }
        }
        recycleLore.add("");
        recycleLore.add("&c▶ 点击进入拆除二次确认");
        inv.setItem(24, makeButton(player, Material.TNT, "&c&l回收/拆除领地核心", recycleLore));
        holder.onClick(24, () -> openRecycleConfirmMenu(player, latest));

        // Slot 40: 关闭菜单
        inv.setItem(40, makeButton(player, Material.DARK_OAK_DOOR, "&7关闭菜单", List.of("&8点击退出")));
        holder.onClick(40, player::closeInventory);

        scheduler.runAtEntity(player, () -> player.openInventory(inv));
    }

    // =========================================================================
    // 3. 快捷 Flags 子菜单
    // =========================================================================

    public void openFlagsMenu(@NotNull Player player, @NotNull PlacedCore core) {
        TerritoryProvider provider = coreService.getTerritoryProvider();
        if (provider == null) {
            messageService.send(player, "territory-provider-unavailable");
            return;
        }
        Optional<TerritoryInfo> optTerritory = coreService.resolveTerritory(provider, core);
        if (optTerritory.isEmpty()) {
            messageService.send(player, "territory-missing");
            return;
        }
        TerritoryInfo territory = optTerritory.get();

        YamlConfiguration gui = configManager.getGuiConfig();
        MenuHolder holder = new MenuHolder(MenuType.FLAGS, core.getId());
        Inventory inv = Bukkit.createInventory(holder, 36,
                messageService.parse(player, "<gradient:#f59e0b:#ef4444>领地快捷权限</gradient> &8| &f" + core.getTerritoryName(), Map.of()));
        holder.setInventory(inv);
        fillBorder(inv, gui.getString("common.border-material", "GRAY_STAINED_GLASS_PANE"));

        ConfigurationSection flagsSec = gui.getConfigurationSection("quick-flags");
        int slot = 10;
        if (flagsSec != null) {
            for (String key : flagsSec.getKeys(false)) {
                ConfigurationSection itemSec = flagsSec.getConfigurationSection(key);
                if (itemSec == null) continue;
                String flagName = provider.getName().equalsIgnoreCase("Dominion")
                        ? itemSec.getString("dominion-flag", key)
                        : itemSec.getString("residence-flag", key);
                String display = itemSec.getString("name", key);
                String desc = itemSec.getString("description", "切换该领地权限开关");
                Material mat = Material.matchMaterial(itemSec.getString("material", "LEVER"));
                if (mat == null) mat = Material.LEVER;

                Boolean current = provider.getFlag(territory, flagName);
                boolean enabled = Boolean.TRUE.equals(current);
                String statusText = current == null ? "&7未知/不支持" : (enabled ? "&a开启 (True)" : "&c关闭 (False)");

                int targetSlot = findNextInnerSlot(inv, slot);
                if (targetSlot < 0) break;
                slot = targetSlot + 1;

                inv.setItem(targetSlot, makeButton(player, mat, display, List.of(
                        "&7" + desc,
                        "&7当前状态: " + statusText,
                        "",
                        "&e▶ 点击切换为 " + (enabled ? "&c关闭" : "&a开启")
                )));
                final boolean nextValue = !enabled;
                holder.onClick(targetSlot, () -> provider.setFlag(player, territory, flagName, nextValue)
                        .thenAccept(ok -> scheduler.runAtEntity(player, () -> {
                            if (Boolean.TRUE.equals(ok)) {
                                messageService.send(player, "flag-toggled", Map.of(
                                        "%flag%", display,
                                        "%state%", nextValue ? "&a开启" : "&c关闭"
                                ));
                            } else {
                                messageService.send(player, "flag-toggle-failed", Map.of("%flag%", flagName));
                            }
                            openFlagsMenu(player, core);
                        })));
            }
        }

        // 返回管理菜单
        inv.setItem(31, makeButton(player, Material.ARROW, "&f返回核心管理", List.of("&7回到领地核心主菜单")));
        holder.onClick(31, () -> openManageMenu(player, core));

        scheduler.runAtEntity(player, () -> player.openInventory(inv));
    }

    // =========================================================================
    // 4. 我的核心列表 GUI
    // =========================================================================

    public void openMyCoresMenu(@NotNull Player player) {
        List<PlacedCore> cores = coreService.getPlayerCores(player.getUniqueId());
        MenuHolder holder = new MenuHolder(MenuType.MY_CORES, null);
        Inventory inv = Bukkit.createInventory(holder, 36,
                messageService.parse(player, "<gradient:#38bdf8:#818cf8><bold>我的领地核心</bold></gradient> &8(" + cores.size() + ")", Map.of()));
        holder.setInventory(inv);
        fillBorder(inv, configManager.getGuiConfig().getString("common.border-material", "GRAY_STAINED_GLASS_PANE"));

        int slot = 10;
        for (PlacedCore core : cores) {
            int targetSlot = findNextInnerSlot(inv, slot);
            if (targetSlot < 0) break;
            slot = targetSlot + 1;

            CoreTier tier = configManager.getTier(core.getTierId());
            Material mat = tier != null ? tier.visual().fallbackMaterial() : Material.BEACON;
            inv.setItem(targetSlot, makeButton(player, mat,
                    "&b" + core.getTerritoryName(),
                    List.of(
                            "&7阶位: &f" + (tier != null ? tier.displayName() : core.getTierId()),
                            "&7范围: &a" + (tier != null ? tier.formatSize() : "未知"),
                            "&7坐标: &f" + core.getWorldName() + " (" + core.getX() + ", " + core.getY() + ", " + core.getZ() + ")",
                            "",
                            "&e▶ 左键传送至领地",
                            "&b▶ 右键打开管理面板"
                    )));
            holder.onClickType(targetSlot, clickType -> {
                if (clickType.isRightClick()) {
                    openManageMenu(player, core);
                } else {
                    player.closeInventory();
                    coreService.teleportToCore(player, core);
                }
            });
        }

        inv.setItem(31, makeButton(player, Material.EMERALD, "&a前往领地核心商店", List.of("&7点击购买新的领地核心")));
        holder.onClick(31, () -> openShopMenu(player));

        scheduler.runAtEntity(player, () -> player.openInventory(inv));
    }

    // =========================================================================
    // 5. 升阶 / 回收二次确认界面
    // =========================================================================

    private void openUpgradeConfirmMenu(@NotNull Player player, @NotNull PlacedCore core, @NotNull CoreTier current, @NotNull CoreTier next) {
        MenuHolder holder = new MenuHolder(MenuType.CONFIRM_UPGRADE, core.getId());
        Inventory inv = Bukkit.createInventory(holder, 27,
                messageService.parse(player, "<gradient:#22c55e:#10b981>确认升阶核心</gradient>", Map.of()));
        holder.setInventory(inv);
        fillBorder(inv, "GRAY_STAINED_GLASS_PANE");

        CurrencyType curr = current.effectiveUpgradeCurrency();
        inv.setItem(13, makeButton(player, Material.ANVIL,
                "&a升阶确认: " + current.displayName() + " &7→ &a" + next.displayName(),
                List.of(
                        "&7新领地范围: &b" + next.formatSize(),
                        "&7需支付差价: &e" + economyService.format(curr, current.upgradePrice()),
                        "&7将以当前核心方块为中心原地扩大领地。"
                )));

        inv.setItem(11, makeButton(player, Material.LIME_WOOL, "&a&l确认升阶", List.of("&7点击扣费并立即扩大领地")));
        holder.onClick(11, () -> {
            player.closeInventory();
            coreService.upgradeCore(player, core);
        });

        inv.setItem(15, makeButton(player, Material.RED_WOOL, "&c取消返回", List.of("&7返回核心管理菜单")));
        holder.onClick(15, () -> openManageMenu(player, core));

        scheduler.runAtEntity(player, () -> player.openInventory(inv));
    }

    private void openRecycleConfirmMenu(@NotNull Player player, @NotNull PlacedCore core) {
        MenuHolder holder = new MenuHolder(MenuType.CONFIRM_RECYCLE, core.getId());
        Inventory inv = Bukkit.createInventory(holder, 27,
                messageService.parse(player, "&c&l确认回收并删除领地？", Map.of()));
        holder.setInventory(inv);
        fillBorder(inv, "RED_STAINED_GLASS_PANE");

        inv.setItem(13, makeButton(player, Material.TNT,
                "&c警告：即将删除领地 " + core.getTerritoryName(),
                List.of(
                        "&7领地保护将立刻解除，核心方块将被回收。",
                        "&7请确认领地内没有重要未保护物品！"
                )));

        inv.setItem(11, makeButton(player, Material.LIME_WOOL, "&a&l确认拆除回收", List.of("&c此操作不可撤销")));
        holder.onClick(11, () -> {
            player.closeInventory();
            coreService.recycleAndRemoveCore(player, core, true);
        });

        inv.setItem(15, makeButton(player, Material.RED_WOOL, "&7取消返回", List.of("&7返回核心管理菜单")));
        holder.onClick(15, () -> openManageMenu(player, core));

        scheduler.runAtEntity(player, () -> player.openInventory(inv));
    }

    // =========================================================================
    // Inventory 事件拦截
    // =========================================================================

    @EventHandler
    public void onInventoryClick(@NotNull InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int slot = event.getRawSlot();
        var typed = holder.typedActions.get(slot);
        if (typed != null) {
            typed.accept(event.getClick());
            return;
        }
        Runnable action = holder.clickActions.get(slot);
        if (action != null) {
            action.run();
        }
    }

    @EventHandler
    public void onInventoryDrag(@NotNull InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    // =========================================================================
    // 工具方法
    // =========================================================================

    private void fillBorder(@NotNull Inventory inv, @NotNull String materialName) {
        Material mat = Material.matchMaterial(materialName);
        if (mat == null || mat.isAir()) mat = Material.GRAY_STAINED_GLASS_PANE;

        ItemStack pane = new ItemStack(mat);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(messageService.parse(" "));
            pane.setItemMeta(meta);
        }

        int size = inv.getSize();
        int rows = size / 9;
        for (int i = 0; i < size; i++) {
            int row = i / 9;
            int col = i % 9;
            if (row == 0 || row == rows - 1 || col == 0 || col == 8) {
                inv.setItem(i, pane);
            }
        }
    }

    private int findNextInnerSlot(@NotNull Inventory inv, int start) {
        int size = inv.getSize();
        int rows = size / 9;
        for (int i = Math.max(10, start); i < size - 9; i++) {
            int row = i / 9;
            int col = i % 9;
            if (row > 0 && row < rows - 1 && col > 0 && col < 8) {
                ItemStack existing = inv.getItem(i);
                if (existing == null || existing.getType().isAir()) {
                    return i;
                }
            }
        }
        return -1;
    }

    @NotNull
    private ItemStack makeButton(@NotNull Player viewer, @NotNull Material material, @NotNull String name, @NotNull List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(messageService.parse(viewer, name, Map.of()));
            meta.lore(messageService.parseList(viewer, lore, Map.of()));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
