package dev.territorialcore.service;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CurrencyType;
import dev.territorialcore.config.DisableRegion;
import dev.territorialcore.config.ExpandFormulaMode;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.hologram.HologramManager;
import dev.territorialcore.item.CoreDisplayManager;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.item.CustomBlockHook;
import dev.territorialcore.model.BoundingBox3D;
import dev.territorialcore.model.ExpandDirection;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.storage.CoreRepository;
import dev.territorialcore.territory.TerritoryInfo;
import dev.territorialcore.territory.TerritoryProvider;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 领地核心核心业务服务：
 * 负责核心购买、放置一键建地、补充核心绑定、领地内移动核心、原位升阶扩容、破坏确认与回收退款。
 */
public final class CoreService {

    private record PendingConfirm(UUID coreId, long expireAtMillis) {
    }

    private record PendingMove(UUID coreId, long expireAtMillis) {
    }

    public enum ChatInputKind {
        EXPAND_BLOCKS,
        RENAME_TERRITORY,
        SET_ENTER_MESSAGE,
        SET_LEAVE_MESSAGE,
        ADD_MEMBER,
        REMOVE_MEMBER
    }

    private record PendingChatInput(UUID coreId, ChatInputKind kind, long expireAtMillis) {
    }

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final CoreRepository repository;
    private final EconomyService economyService;
    private final CoreItemService itemService;
    private final CustomBlockHook customBlockHook;
    private final CoreDisplayManager displayManager;
    private final HologramManager hologramManager;
    private final ActionExecutor actionExecutor;
    private final ParticlePreviewService previewService;
    private final PlatformScheduler scheduler;
    private final Supplier<TerritoryProvider> territoryProviderSupplier;

    private final Map<UUID, PendingConfirm> pendingBreakConfirms = new ConcurrentHashMap<>();
    private final Map<UUID, PendingMove> pendingMoves = new ConcurrentHashMap<>();
    private final Map<UUID, PendingChatInput> pendingChatInputs = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledTask> activeExpandCountdowns = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> activeOperations = new ConcurrentHashMap<>();

    public CoreService(
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull CoreRepository repository,
            @NotNull EconomyService economyService,
            @NotNull CoreItemService itemService,
            @NotNull CustomBlockHook customBlockHook,
            @NotNull CoreDisplayManager displayManager,
            @NotNull HologramManager hologramManager,
            @NotNull ActionExecutor actionExecutor,
            @NotNull ParticlePreviewService previewService,
            @NotNull PlatformScheduler scheduler,
            @NotNull Supplier<TerritoryProvider> territoryProviderSupplier
    ) {
        this.configManager = configManager;
        this.messageService = messageService;
        this.repository = repository;
        this.economyService = economyService;
        this.itemService = itemService;
        this.customBlockHook = customBlockHook;
        this.displayManager = displayManager;
        this.hologramManager = hologramManager;
        this.actionExecutor = actionExecutor;
        this.previewService = previewService;
        this.scheduler = scheduler;
        this.territoryProviderSupplier = territoryProviderSupplier;
    }

    @Nullable
    public TerritoryProvider getTerritoryProvider() {
        return territoryProviderSupplier.get();
    }

    public boolean isInMoveMode(@NotNull UUID playerId) {
        PendingMove pending = pendingMoves.get(playerId);
        if (pending == null) return false;
        if (System.currentTimeMillis() > pending.expireAtMillis()) {
            pendingMoves.remove(playerId);
            return false;
        }
        return true;
    }

    public boolean isAwaitingChatInput(@NotNull UUID playerId) {
        PendingChatInput pending = pendingChatInputs.get(playerId);
        if (pending == null) return false;
        if (System.currentTimeMillis() > pending.expireAtMillis()) {
            pendingChatInputs.remove(playerId);
            return false;
        }
        return true;
    }

    public boolean isAwaitingExpandInput(@NotNull UUID playerId) {
        return isAwaitingChatInput(playerId);
    }

    public void clearPlayerSession(@NotNull UUID playerId) {
        pendingBreakConfirms.remove(playerId);
        pendingMoves.remove(playerId);
        pendingChatInputs.remove(playerId);
        ScheduledTask countdown = activeExpandCountdowns.remove(playerId);
        if (countdown != null) {
            countdown.cancel();
        }
        activeOperations.remove(playerId);
        previewService.clearPlayer(playerId);
    }

    // =========================================================================
    // 1. 商店购买核心
    // =========================================================================

    public boolean purchaseCore(@NotNull Player player, @NotNull CoreTier tier) {
        if (!player.hasPermission("territorialcore.shop")) {
            messageService.send(player, "no-permission");
            return false;
        }
        if (!tier.placePermission().isBlank() && !player.hasPermission(tier.placePermission())) {
            messageService.send(player, "tier-no-permission", Map.of("%tier%", tier.displayName()));
            return false;
        }
        CurrencyType currency = tier.currency();
        double price = tier.price();
        if (price > 0 && currency != CurrencyType.FREE) {
            if (!economyService.isSupported(currency)) {
                messageService.send(player, "currency-unavailable", Map.of("%currency%", configManager.getCurrencyDisplayName(currency)));
                return false;
            }
            if (!economyService.has(player, currency, price)) {
                messageService.send(player, "not-enough-currency", Map.of(
                        "%price%", economyService.formatPrice(currency, price),
                        "%balance%", economyService.formatBalance(currency, economyService.getBalance(player, currency))
                ));
                return false;
            }
            if (!economyService.withdraw(player, currency, price)) {
                messageService.send(player, "payment-failed");
                return false;
            }
        }

        ItemStack item = itemService.createTierCoreItem(tier, currency, price, player);
        itemService.giveOrDrop(player, item);
        messageService.send(player, "shop-purchase-success", Map.of(
                "%tier%", tier.displayName(),
                "%price%", economyService.format(currency, price)
        ));
        return true;
    }

    // =========================================================================
    // 2. 放置阶位领地核心 -> 一键创建领地
    // =========================================================================

    /**
     * 校验并在后台异步创建领地。返回 true 表示事件允许放置，返回 false 表示校验未通过应立即取消放置事件。
     */
    public boolean handleTierCorePlace(@NotNull Player player, @NotNull Block placedBlock, @NotNull ItemStack itemInHand) {
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return false;
        }
        if (!player.hasPermission("territorialcore.use")) {
            messageService.send(player, "no-permission");
            return false;
        }
        CoreTier tier = configManager.getTier(itemService.getTierId(itemInHand));
        if (tier == null) {
            messageService.send(player, "invalid-tier");
            return false;
        }
        if (!tier.placePermission().isBlank() && !player.hasPermission(tier.placePermission())) {
            messageService.send(player, "tier-no-permission", Map.of("%tier%", tier.displayName()));
            return false;
        }

        Location loc = placedBlock.getLocation();
        World world = loc.getWorld();
        if (world == null) return false;

        boolean ignoreChecks = player.hasPermission("territorialcore.place.ignore");
        if (!ignoreChecks) {
            if (configManager.isWorldDisabled(world.getName())) {
                messageService.send(player, "world-disabled", Map.of("%world%", world.getName()));
                return false;
            }
            int maxCores = configManager.getMaxCoresPerPlayer();
            if (maxCores > 0 && repository.countByOwner(player.getUniqueId()) >= maxCores) {
                messageService.send(player, "max-cores-reached", Map.of("%max%", String.valueOf(maxCores)));
                return false;
            }
        }

        BoundingBox3D bounds = BoundingBox3D.aroundCenter(loc, tier.sizeX(), tier.sizeY(), tier.sizeZ(), tier.ignoreY());

        if (!ignoreChecks) {
            for (DisableRegion region : configManager.getDisableRegions()) {
                if (region.box().intersects(bounds)) {
                    messageService.send(player, "in-disable-range");
                    return false;
                }
            }
        }

        String collision = provider.findCollision(world, bounds, null);
        if (collision != null) {
            messageService.send(player, "territory-collision", Map.of("%collision%", collision));
            previewService.highlightForPlayer(player, bounds, 5);
            return false;
        }

        if (activeOperations.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            messageService.send(player, "operation-in-progress");
            return false;
        }

        String territoryName = generateUniqueTerritoryName(player, tier, provider);
        CurrencyType paidCurrency = itemService.getPaidCurrency(itemInHand);
        double paidAmount = itemService.getPaidAmount(itemInHand);

        ItemStack refundCopy = itemInHand.clone();
        refundCopy.setAmount(1);

        provider.createTerritory(player, territoryName, world, bounds, loc, tier.defaultFlags())
                .whenComplete((result, throwable) -> {
                    activeOperations.remove(player.getUniqueId());
                    if (throwable != null || result == null || !result.success() || result.territory() == null) {
                        String reason = (result != null && result.errorMessage() != null)
                                ? result.errorMessage()
                                : (throwable != null ? throwable.getMessage() : "未知错误");
                        scheduler.runAtLocation(loc, () -> customBlockHook.removeCoreBlock(loc, player));
                        scheduler.runAtEntity(player, () -> {
                            itemService.giveOrDrop(player, refundCopy);
                            messageService.send(player, "create-failed", Map.of("%reason%", reason));
                        });
                        return;
                    }

                    TerritoryInfo info = result.territory();
                    PlacedCore core = new PlacedCore(
                            UUID.randomUUID(),
                            info.id(),
                            info.name(),
                            info.providerName(),
                            player.getUniqueId(),
                            player.getName(),
                            tier.id(),
                            world.getName(),
                            loc.getBlockX(),
                            loc.getBlockY(),
                            loc.getBlockZ(),
                            configManager.isHologramEnabledByDefault(),
                            paidCurrency.name(),
                            paidAmount,
                            System.currentTimeMillis()
                    );

                    repository.save(core);
                    scheduler.runAtLocation(loc, () -> {
                        if (displayManager.shouldUseOverlay(tier.visual())) {
                            loc.getBlock().setType(tier.visual().overlayBaseMaterial(), true);
                            displayManager.refresh(core);
                        }
                        if (core.isHologramEnabled()) {
                            hologramManager.refresh(core);
                        }
                    });

                    scheduler.runAtEntity(player, () -> {
                        Map<String, String> placeholders = configManager.buildCorePlaceholders(core, tier);
                        placeholders.put("%player%", player.getName());
                        previewService.highlightForPlayer(player, info.bounds(), 6);
                        actionExecutor.execute(player, tier.successActions(), placeholders);
                    });
                });

        return true;
    }

    // =========================================================================
    // 3. 放置补充核心 -> 绑定已有无核心领地
    // =========================================================================

    public boolean handleSupplementCorePlace(@NotNull Player player, @NotNull Block placedBlock) {
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return false;
        }
        Location loc = placedBlock.getLocation();
        Optional<TerritoryInfo> optTerritory = provider.getTerritoryAt(loc);
        if (optTerritory.isEmpty()) {
            messageService.send(player, "supplement-not-in-territory");
            return false;
        }
        TerritoryInfo territory = optTerritory.get();
        if (!territory.isOwner(player.getUniqueId()) && !player.hasPermission("territorialcore.put.ignore")) {
            messageService.send(player, "supplement-not-owner", Map.of("%territory%", territory.name()));
            return false;
        }
        if (repository.findByTerritoryName(territory.name()).isPresent()
                || repository.findByTerritoryId(territory.id()).isPresent()) {
            messageService.send(player, "supplement-already-has-core", Map.of("%territory%", territory.name()));
            return false;
        }

        CoreTier matchedTier = matchClosestTier(territory.bounds());
        PlacedCore core = new PlacedCore(
                UUID.randomUUID(),
                territory.id(),
                territory.name(),
                territory.providerName(),
                territory.ownerUuid(),
                territory.ownerName(),
                matchedTier != null ? matchedTier.id() : configManager.getSupplementDefaultTierId(),
                loc.getWorld().getName(),
                loc.getBlockX(),
                loc.getBlockY(),
                loc.getBlockZ(),
                configManager.isHologramEnabledByDefault(),
                CurrencyType.FREE.name(),
                0.0,
                System.currentTimeMillis()
        );
        repository.save(core);
        var supplementVisual = configManager.getSupplementCoreVisual();
        scheduler.runAtLocation(loc, () -> {
            if (displayManager.shouldUseOverlay(supplementVisual)) {
                loc.getBlock().setType(supplementVisual.overlayBaseMaterial(), true);
                displayManager.refresh(core);
            }
            if (core.isHologramEnabled()) {
                hologramManager.refresh(core);
            }
        });

        messageService.send(player, "supplement-bind-success", configManager.buildCorePlaceholders(core, matchedTier));
        return true;
    }

    // =========================================================================
    // 4. 领地内移动核心方块位置
    // =========================================================================

    public void beginMoveMode(@NotNull Player player, @NotNull PlacedCore core) {
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        int timeout = configManager.getMoveTimeoutSeconds();
        pendingMoves.put(player.getUniqueId(), new PendingMove(core.getId(), System.currentTimeMillis() + timeout * 1000L));
        messageService.send(player, "move-mode-entered", Map.of(
                "%territory%", core.getTerritoryName(),
                "%seconds%", String.valueOf(timeout)
        ));
    }

    public boolean cancelMoveMode(@NotNull Player player) {
        boolean removed = pendingMoves.remove(player.getUniqueId()) != null;
        if (removed) {
            messageService.send(player, "move-mode-cancelled");
        }
        return removed;
    }

    /**
     * 处于移动模式时点击新目标位置完成核心迁移。
     */
    public boolean completeMoveTo(@NotNull Player player, @NotNull Location targetBlockLoc) {
        PendingMove pending = pendingMoves.get(player.getUniqueId());
        if (pending == null) {
            return false;
        }
        if (System.currentTimeMillis() > pending.expireAtMillis()) {
            pendingMoves.remove(player.getUniqueId());
            messageService.send(player, "move-mode-expired");
            return false;
        }
        Optional<PlacedCore> optCore = repository.findById(pending.coreId());
        if (optCore.isEmpty()) {
            pendingMoves.remove(player.getUniqueId());
            messageService.send(player, "core-not-found");
            return false;
        }
        PlacedCore core = optCore.get();
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return false;
        }

        World world = targetBlockLoc.getWorld();
        if (world == null || !world.getName().equalsIgnoreCase(core.getWorldName())) {
            messageService.send(player, "move-outside-territory");
            return false;
        }

        Optional<TerritoryInfo> atTarget = provider.getTerritoryAt(targetBlockLoc);
        if (atTarget.isEmpty() || (!atTarget.get().id().equals(core.getTerritoryId()) && !atTarget.get().name().equalsIgnoreCase(core.getTerritoryName()))) {
            messageService.send(player, "move-outside-territory");
            return false;
        }

        if (repository.findByLocation(world.getName(), targetBlockLoc.getBlockX(), targetBlockLoc.getBlockY(), targetBlockLoc.getBlockZ()).isPresent()) {
            messageService.send(player, "move-target-occupied");
            return false;
        }

        Block targetBlock = targetBlockLoc.getBlock();
        if (!targetBlock.getType().isAir() && !targetBlock.isReplaceable()) {
            messageService.send(player, "move-target-not-empty");
            return false;
        }

        pendingMoves.remove(player.getUniqueId());
        Location oldLoc = core.toLocation();
        CoreTier tier = configManager.getTier(core.getTierId());

        if (oldLoc != null) {
            hologramManager.remove(core);
            displayManager.remove(core);
            scheduler.runAtLocation(oldLoc, () -> customBlockHook.removeCoreBlock(oldLoc, player));
        }

        PlacedCore moved = core.withLocation(world.getName(), targetBlockLoc.getBlockX(), targetBlockLoc.getBlockY(), targetBlockLoc.getBlockZ());
        repository.save(moved);

        scheduler.runAtLocation(targetBlockLoc, () -> {
            if (tier != null) {
                customBlockHook.placeCoreBlock(targetBlockLoc, tier.visual());
            } else {
                targetBlockLoc.getBlock().setType(Material.BEACON, true);
            }
            displayManager.refresh(moved);
            if (moved.isHologramEnabled()) {
                hologramManager.refresh(moved);
            }
        });

        messageService.send(player, "move-success", configManager.buildCorePlaceholders(moved, tier));
        return true;
    }

    // =========================================================================
    // 5. 原位升阶核心并扩大领地范围
    // =========================================================================

    public void upgradeCore(@NotNull Player player, @NotNull PlacedCore core) {
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return;
        }
        CoreTier currentTier = configManager.getTier(core.getTierId());
        if (currentTier == null || !currentTier.canUpgrade()) {
            messageService.send(player, "upgrade-max-tier");
            return;
        }
        CoreTier nextTier = configManager.getTier(currentTier.nextTierId());
        if (nextTier == null) {
            messageService.send(player, "upgrade-max-tier");
            return;
        }
        if (!nextTier.placePermission().isBlank() && !player.hasPermission(nextTier.placePermission())) {
            messageService.send(player, "tier-no-permission", Map.of("%tier%", nextTier.displayName()));
            return;
        }

        Optional<TerritoryInfo> optTerritory = resolveTerritory(provider, core);
        if (optTerritory.isEmpty()) {
            messageService.send(player, "territory-missing");
            return;
        }
        Location coreLoc = core.toLocation();
        if (coreLoc == null || coreLoc.getWorld() == null) {
            messageService.send(player, "world-unloaded");
            return;
        }

        World world = coreLoc.getWorld();
        TerritoryInfo territory = optTerritory.get();
        BoundingBox3D tierDefaultBounds = BoundingBox3D.aroundCenter(coreLoc, nextTier.sizeX(), nextTier.sizeY(), nextTier.sizeZ(), nextTier.ignoreY());
        // 与当前领地边界取外包并集，防止升阶时缩减玩家之前通过「自定义扩展」拉大的边界
        BoundingBox3D targetBounds = territory.bounds().union(tierDefaultBounds);

        if (!player.hasPermission("territorialcore.place.ignore")) {
            for (DisableRegion region : configManager.getDisableRegions()) {
                if (region.box().intersects(targetBounds)) {
                    messageService.send(player, "upgrade-collision-disable-range");
                    return;
                }
            }
        }
        String collision = provider.findCollision(world, targetBounds, territory.id());
        if (collision != null) {
            messageService.send(player, "upgrade-collision", Map.of("%collision%", collision));
            previewService.highlightForPlayer(player, targetBounds, 6);
            return;
        }

        CurrencyType upgradeCurrency = currentTier.effectiveUpgradeCurrency();
        double upgradePrice = currentTier.upgradePrice();
        if (upgradePrice > 0 && upgradeCurrency != CurrencyType.FREE) {
            if (!economyService.isSupported(upgradeCurrency)) {
                messageService.send(player, "currency-unavailable", Map.of("%currency%", configManager.getCurrencyDisplayName(upgradeCurrency)));
                return;
            }
            if (!economyService.has(player, upgradeCurrency, upgradePrice)) {
                messageService.send(player, "not-enough-currency", Map.of(
                        "%price%", economyService.formatPrice(upgradeCurrency, upgradePrice),
                        "%balance%", economyService.formatBalance(upgradeCurrency, economyService.getBalance(player, upgradeCurrency))
                ));
                return;
            }
            if (!economyService.withdraw(player, upgradeCurrency, upgradePrice)) {
                messageService.send(player, "payment-failed");
                return;
            }
        }

        if (activeOperations.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            if (upgradePrice > 0 && upgradeCurrency != CurrencyType.FREE) {
                economyService.deposit(player, upgradeCurrency, upgradePrice);
            }
            messageService.send(player, "operation-in-progress");
            return;
        }

        provider.resizeTerritory(player, territory, world, targetBounds)
                .whenComplete((result, throwable) -> {
                    activeOperations.remove(player.getUniqueId());
                    if (throwable != null || result == null || !result.success()) {
                        String reason = (result != null && result.errorMessage() != null)
                                ? result.errorMessage()
                                : (throwable != null ? throwable.getMessage() : "未知错误");
                        scheduler.runAtEntity(player, () -> {
                            if (upgradePrice > 0 && upgradeCurrency != CurrencyType.FREE) {
                                economyService.deposit(player, upgradeCurrency, upgradePrice);
                            }
                            messageService.send(player, "upgrade-failed", Map.of("%reason%", reason));
                        });
                        return;
                    }

                    // 计算累计退款基数
                    String newCurrency = core.getPaidCurrency();
                    double newPaidAmount = core.getPaidAmount();
                    if (upgradePrice > 0 && upgradeCurrency != CurrencyType.FREE) {
                        if (newPaidAmount <= 0 || CurrencyType.FREE.name().equalsIgnoreCase(newCurrency)) {
                            newCurrency = upgradeCurrency.name();
                            newPaidAmount = upgradePrice;
                        } else if (upgradeCurrency.name().equalsIgnoreCase(newCurrency)) {
                            newPaidAmount += upgradePrice;
                        }
                    }

                    PlacedCore upgraded = core.withTierAndPayment(nextTier.id(), newCurrency, newPaidAmount);
                    repository.save(upgraded);

                    scheduler.runAtLocation(coreLoc, () -> {
                        customBlockHook.placeCoreBlock(coreLoc, nextTier.visual());
                        displayManager.refresh(upgraded);
                        hologramManager.refresh(upgraded);
                    });

                    scheduler.runAtEntity(player, () -> {
                        Map<String, String> placeholders = configManager.buildCorePlaceholders(upgraded, nextTier);
                        placeholders.put("%old_tier%", currentTier.displayName());
                        placeholders.put("%new_tier%", nextTier.displayName());
                        placeholders.put("%price%", economyService.format(upgradeCurrency, upgradePrice));
                        if (result.territory() != null) {
                            previewService.highlightForPlayer(player, result.territory().bounds(), 8);
                        }
                        messageService.send(player, "upgrade-success", placeholders);
                    });
                });
    }

    // =========================================================================
    // 5.5 自定义方向扩展（聊天输入格数 -> 3秒倒计时瞄准朝向 -> 倍率乘积计费延伸）
    // =========================================================================

    public void beginCustomExpand(@NotNull Player player, @NotNull PlacedCore core) {
        if (!configManager.isCustomExpandEnabled()) {
            messageService.send(player, "expand-disabled");
            return;
        }
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return;
        }
        if (resolveTerritory(provider, core).isEmpty()) {
            messageService.send(player, "territory-missing");
            return;
        }
        if (activeExpandCountdowns.containsKey(player.getUniqueId())) {
            messageService.send(player, "operation-in-progress");
            return;
        }

        int timeout = configManager.getCustomExpandInputTimeoutSeconds();
        pendingChatInputs.put(player.getUniqueId(), new PendingChatInput(core.getId(), ChatInputKind.EXPAND_BLOCKS, System.currentTimeMillis() + timeout * 1000L));

        CoreTier tier = configManager.getTier(core.getTierId());
        double effectiveMultiplier = configManager.getCustomExpandGlobalMultiplier() * (tier != null ? tier.expandMultiplier() : 1.0);
        String formulaDesc = configManager.getCustomExpandFormula() == ExpandFormulaMode.PER_AREA
                ? "新增平面面积 × 单价 × 倍率"
                : "延伸格数 × 单价 × 倍率";

        int maxBlocks = configManager.getCustomExpandMaxBlocksPerOp();
        String maxLabel = maxBlocks > 0 ? String.valueOf(maxBlocks) : "不限";

        messageService.send(player, "expand-input-prompt", Map.of(
                "%territory%", core.getTerritoryName(),
                "%min%", String.valueOf(configManager.getCustomExpandMinBlocks()),
                "%max%", maxLabel,
                "%seconds%", String.valueOf(timeout),
                "%formula%", formulaDesc,
                "%base_price%", economyService.formatPrice(configManager.getCustomExpandCurrency(), configManager.getCustomExpandBasePrice()),
                "%multiplier%", String.format(Locale.ROOT, "%.2f", effectiveMultiplier)
        ));
    }

    // =========================================================================
    // 5.6 领地改名 / 欢迎语 / 成员管理 / 设传送点（聊天栏私密输入路由）
    // =========================================================================

    public void beginChatAction(@NotNull Player player, @NotNull PlacedCore core, @NotNull ChatInputKind kind) {
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return;
        }
        if (resolveTerritory(provider, core).isEmpty()) {
            messageService.send(player, "territory-missing");
            return;
        }
        int timeout = configManager.getCustomExpandInputTimeoutSeconds();
        pendingChatInputs.put(player.getUniqueId(), new PendingChatInput(core.getId(), kind, System.currentTimeMillis() + timeout * 1000L));

        Map<String, String> ph = Map.of(
                "%territory%", core.getTerritoryName(),
                "%seconds%", String.valueOf(timeout)
        );
        switch (kind) {
            case RENAME_TERRITORY -> messageService.send(player, "rename-input-prompt", ph);
            case SET_ENTER_MESSAGE -> messageService.send(player, "enter-msg-input-prompt", ph);
            case SET_LEAVE_MESSAGE -> messageService.send(player, "leave-msg-input-prompt", ph);
            case ADD_MEMBER -> messageService.send(player, "member-add-input-prompt", ph);
            case REMOVE_MEMBER -> messageService.send(player, "member-remove-input-prompt", ph);
            default -> {
            }
        }
    }

    public void setTerritoryTpHere(@NotNull Player player, @NotNull PlacedCore core) {
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return;
        }
        Optional<TerritoryInfo> opt = resolveTerritory(provider, core);
        if (opt.isEmpty()) {
            messageService.send(player, "territory-missing");
            return;
        }
        TerritoryInfo territory = opt.get();
        if (!territory.bounds().contains(player.getLocation())) {
            messageService.send(player, "settp-outside-territory", Map.of("%territory%", territory.name()));
            return;
        }
        provider.setTeleportLocation(player, territory, player.getLocation()).thenAccept(ok ->
                scheduler.runAtEntity(player, () -> messageService.send(player,
                        Boolean.TRUE.equals(ok) ? "settp-success" : "settp-failed",
                        Map.of("%territory%", territory.name()))));
    }

    /**
     * 统一处理来自 AsyncChatEvent 的私密输入（改名 / 欢迎语 / 成员增删 / 自定义扩展格数）。
     */
    public void handleChatInput(@NotNull Player player, @NotNull String rawInput) {
        PendingChatInput pending = pendingChatInputs.get(player.getUniqueId());
        if (pending == null) {
            return;
        }
        if (System.currentTimeMillis() > pending.expireAtMillis()) {
            pendingChatInputs.remove(player.getUniqueId());
            messageService.send(player, "chat-input-expired");
            return;
        }

        String trimmed = rawInput.trim();
        if (trimmed.equalsIgnoreCase("cancel") || trimmed.equals("取消") || trimmed.equals("退出")) {
            pendingChatInputs.remove(player.getUniqueId());
            messageService.send(player, "chat-input-cancelled");
            return;
        }

        if (pending.kind() == ChatInputKind.EXPAND_BLOCKS) {
            handleExpandNumberInput(player, pending, trimmed);
            return;
        }

        pendingChatInputs.remove(player.getUniqueId());
        Optional<PlacedCore> optCore = repository.findById(pending.coreId());
        if (optCore.isEmpty()) {
            messageService.send(player, "core-not-found");
            return;
        }
        PlacedCore core = optCore.get();
        TerritoryProvider provider = getTerritoryProvider();
        Optional<TerritoryInfo> optTerritory = provider != null ? resolveTerritory(provider, core) : Optional.empty();
        if (provider == null || optTerritory.isEmpty()) {
            messageService.send(player, "territory-missing");
            return;
        }
        TerritoryInfo territory = optTerritory.get();

        switch (pending.kind()) {
            case RENAME_TERRITORY -> executeRename(player, core, territory, provider, trimmed);
            case SET_ENTER_MESSAGE -> executeSetMessage(player, territory, provider, true, trimmed);
            case SET_LEAVE_MESSAGE -> executeSetMessage(player, territory, provider, false, trimmed);
            case ADD_MEMBER -> executeMemberChange(player, territory, provider, trimmed, true);
            case REMOVE_MEMBER -> executeMemberChange(player, territory, provider, trimmed, false);
            default -> {
            }
        }
    }

    private void executeRename(@NotNull Player player, @NotNull PlacedCore core, @NotNull TerritoryInfo territory,
                               @NotNull TerritoryProvider provider, @NotNull String newName) {
        if (newName.length() < 2 || newName.length() > 32 || !newName.matches("[a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+")) {
            messageService.send(player, "rename-invalid");
            return;
        }
        if (provider.existsByName(newName) || repository.findByTerritoryName(newName).isPresent()) {
            messageService.send(player, "rename-duplicate", Map.of("%name%", newName));
            return;
        }
        String oldName = core.getTerritoryName();
        provider.renameTerritory(player, territory, newName).whenComplete((res, ex) -> {
            if (ex != null || res == null || !res.success() || res.territory() == null) {
                String reason = (res != null && res.errorMessage() != null) ? res.errorMessage()
                        : (ex != null ? ex.getMessage() : "改名失败");
                scheduler.runAtEntity(player, () -> messageService.send(player, "rename-failed", Map.of("%reason%", reason)));
                return;
            }
            TerritoryInfo updatedInfo = res.territory();
            PlacedCore updatedCore = core.withTerritoryIdentity(updatedInfo.id(), updatedInfo.name());
            repository.save(updatedCore);
            hologramManager.refresh(updatedCore);
            scheduler.runAtEntity(player, () -> messageService.send(player, "rename-success", Map.of(
                    "%old_name%", oldName,
                    "%new_name%", updatedInfo.name()
            )));
        });
    }

    private void executeSetMessage(@NotNull Player player, @NotNull TerritoryInfo territory,
                                   @NotNull TerritoryProvider provider, boolean isEnter, @NotNull String text) {
        String actual = text.equalsIgnoreCase("clear") || text.equals("清空") ? "" : text;
        provider.setTerritoryMessage(player, territory, isEnter, actual).thenAccept(ok ->
                scheduler.runAtEntity(player, () -> {
                    if (Boolean.TRUE.equals(ok)) {
                        messageService.send(player, isEnter ? "enter-msg-success" : "leave-msg-success", Map.of(
                                "%territory%", territory.name(),
                                "%message%", actual.isEmpty() ? "&7(已清空)" : actual
                        ));
                    } else {
                        messageService.send(player, "msg-update-failed");
                    }
                }));
    }

    private void executeMemberChange(@NotNull Player player, @NotNull TerritoryInfo territory,
                                     @NotNull TerritoryProvider provider, @NotNull String targetName, boolean isAdd) {
        var future = isAdd
                ? provider.addMember(player, territory, targetName)
                : provider.removeMember(player, territory, targetName);
        future.whenComplete((res, ex) -> scheduler.runAtEntity(player, () -> {
            if (ex != null || res == null || !res.success()) {
                String reason = (res != null && res.errorMessage() != null) ? res.errorMessage()
                        : (ex != null ? ex.getMessage() : "操作失败");
                messageService.send(player, "member-change-failed", Map.of("%reason%", reason));
            } else {
                messageService.send(player, isAdd ? "member-add-success" : "member-remove-success", Map.of(
                        "%territory%", territory.name(),
                        "%target%", targetName
                ));
            }
        }));
    }

    private void handleExpandNumberInput(@NotNull Player player, @NotNull PendingChatInput pending, @NotNull String trimmed) {
        int minBlocks = configManager.getCustomExpandMinBlocks();
        int maxBlocks = configManager.getCustomExpandMaxBlocksPerOp();
        String maxLabel = maxBlocks > 0 ? String.valueOf(maxBlocks) : "不限";
        int blocks;
        try {
            blocks = Integer.parseInt(trimmed);
        } catch (NumberFormatException ignored) {
            messageService.send(player, "expand-invalid-number", Map.of(
                    "%min%", String.valueOf(minBlocks),
                    "%max%", maxLabel
            ));
            return;
        }

        if (blocks < minBlocks || (maxBlocks > 0 && blocks > maxBlocks)) {
            messageService.send(player, "expand-invalid-number", Map.of(
                    "%min%", String.valueOf(minBlocks),
                    "%max%", maxLabel
            ));
            return;
        }

        pendingChatInputs.remove(player.getUniqueId());
        Optional<PlacedCore> optCore = repository.findById(pending.coreId());
        if (optCore.isEmpty()) {
            messageService.send(player, "core-not-found");
            return;
        }
        startExpandCountdown(player, optCore.get(), blocks);
    }

    private void startExpandCountdown(@NotNull Player player, @NotNull PlacedCore core, int blocks) {
        int totalSeconds = configManager.getCustomExpandCountdownSeconds();
        AtomicInteger remaining = new AtomicInteger(totalSeconds);
        CoreTier tier = configManager.getTier(core.getTierId());

        messageService.send(player, "expand-countdown-started", Map.of(
                "%blocks%", String.valueOf(blocks),
                "%seconds%", String.valueOf(totalSeconds)
        ));

        ScheduledTask task = scheduler.runAtEntityTimer(player, scheduledTask -> {
            if (!player.isOnline()) {
                scheduledTask.cancel();
                activeExpandCountdowns.remove(player.getUniqueId());
                return;
            }
            TerritoryProvider provider = getTerritoryProvider();
            Optional<TerritoryInfo> optTerritory = provider != null ? resolveTerritory(provider, core) : Optional.empty();
            if (provider == null || optTerritory.isEmpty()) {
                scheduledTask.cancel();
                activeExpandCountdowns.remove(player.getUniqueId());
                messageService.send(player, "territory-missing");
                return;
            }

            TerritoryInfo territory = optTerritory.get();
            World world = player.getWorld();
            if (!world.getName().equalsIgnoreCase(core.getWorldName())) {
                scheduledTask.cancel();
                activeExpandCountdowns.remove(player.getUniqueId());
                messageService.send(player, "expand-wrong-world");
                return;
            }

            boolean allowVertical = isVerticalExpandAllowed(territory, tier, world);
            ExpandDirection facing = ExpandDirection.fromLook(player.getLocation().getYaw(), player.getLocation().getPitch(), allowVertical);
            double estCost = calculateCustomExpandCost(territory.bounds(), facing, blocks, tier);
            CurrencyType currency = configManager.getCustomExpandCurrency();
            BoundingBox3D previewBox = territory.bounds().expand(facing, blocks, world.getMinHeight(), world.getMaxHeight() - 1);

            int sec = remaining.getAndDecrement();
            if (sec > 0) {
                previewService.highlightForPlayer(player, previewBox, 2);
                Component titleComp = messageService.parse(player, "<gradient:#facc15:#f97316><bold>" + sec + "</bold></gradient>", Map.of());
                Component subComp = messageService.parse(player,
                        "&7朝向: &b" + facing.getDisplayLabel() + " &8| &7延伸 &f" + blocks + " 格 &8| &7预计 &e" + economyService.formatPrice(currency, estCost),
                        Map.of());
                player.showTitle(Title.title(titleComp, subComp, Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ofMillis(150))));
                player.sendActionBar(subComp);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.0f + (totalSeconds - sec) * 0.2f);
                return;
            }

            // 倒计时归零：锁定最终朝向并执行扩展
            scheduledTask.cancel();
            activeExpandCountdowns.remove(player.getUniqueId());
            executeCustomExpand(player, core, territory, tier, world, facing, blocks);
        }, 1L, 20L);

        activeExpandCountdowns.put(player.getUniqueId(), task);
    }

    private void executeCustomExpand(
            @NotNull Player player,
            @NotNull PlacedCore core,
            @NotNull TerritoryInfo territory,
            @Nullable CoreTier tier,
            @NotNull World world,
            @NotNull ExpandDirection direction,
            int blocks
    ) {
        TerritoryProvider provider = getTerritoryProvider();
        if (provider == null || !provider.isAvailable()) {
            messageService.send(player, "territory-provider-unavailable");
            return;
        }

        BoundingBox3D currentBounds = territory.bounds();
        BoundingBox3D targetBounds = currentBounds.expand(direction, blocks, world.getMinHeight(), world.getMaxHeight() - 1);
        if (targetBounds.equals(currentBounds)) {
            messageService.send(player, "expand-reached-world-limit", Map.of("%direction%", direction.getDisplayLabel()));
            return;
        }

        int maxSpan = configManager.getCustomExpandMaxTerritorySpan();
        if (maxSpan > 0 && !player.hasPermission("territorialcore.place.ignore")
                && (targetBounds.getLengthX() > maxSpan || targetBounds.getLengthZ() > maxSpan)) {
            messageService.send(player, "expand-max-span-reached", Map.of("%max_span%", String.valueOf(maxSpan)));
            return;
        }

        if (!player.hasPermission("territorialcore.place.ignore")) {
            for (DisableRegion region : configManager.getDisableRegions()) {
                if (region.box().intersects(targetBounds)) {
                    messageService.send(player, "expand-collision-disable-range");
                    return;
                }
            }
        }

        String collision = provider.findCollision(world, targetBounds, territory.id());
        if (collision != null) {
            messageService.send(player, "expand-collision", Map.of("%collision%", collision));
            previewService.highlightForPlayer(player, targetBounds, 6);
            return;
        }

        CurrencyType currency = configManager.getCustomExpandCurrency();
        double cost = calculateCustomExpandCost(currentBounds, direction, blocks, tier);
        if (cost > 0 && currency != CurrencyType.FREE) {
            if (!economyService.isSupported(currency)) {
                messageService.send(player, "currency-unavailable", Map.of("%currency%", configManager.getCurrencyDisplayName(currency)));
                return;
            }
            if (!economyService.has(player, currency, cost)) {
                messageService.send(player, "not-enough-currency", Map.of(
                        "%price%", economyService.formatPrice(currency, cost),
                        "%balance%", economyService.formatBalance(currency, economyService.getBalance(player, currency))
                ));
                return;
            }
            if (!economyService.withdraw(player, currency, cost)) {
                messageService.send(player, "payment-failed");
                return;
            }
        }

        if (activeOperations.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            if (cost > 0 && currency != CurrencyType.FREE) {
                economyService.deposit(player, currency, cost);
            }
            messageService.send(player, "operation-in-progress");
            return;
        }

        provider.resizeTerritory(player, territory, world, targetBounds)
                .whenComplete((result, throwable) -> {
                    activeOperations.remove(player.getUniqueId());
                    if (throwable != null || result == null || !result.success()) {
                        String reason = (result != null && result.errorMessage() != null)
                                ? result.errorMessage()
                                : (throwable != null ? throwable.getMessage() : "未知错误");
                        scheduler.runAtEntity(player, () -> {
                            if (cost > 0 && currency != CurrencyType.FREE) {
                                economyService.deposit(player, currency, cost);
                            }
                            messageService.send(player, "expand-failed", Map.of("%reason%", reason));
                        });
                        return;
                    }

                    // 可选将扩展费用累加到退款基数
                    if (configManager.isCustomExpandAddToRefund() && cost > 0 && currency != CurrencyType.FREE) {
                        String paidCurr = core.getPaidCurrency();
                        double paidAmt = core.getPaidAmount();
                        if (paidAmt <= 0 || CurrencyType.FREE.name().equalsIgnoreCase(paidCurr)) {
                            repository.save(core.withTierAndPayment(core.getTierId(), currency.name(), cost));
                        } else if (currency.name().equalsIgnoreCase(paidCurr)) {
                            repository.save(core.withTierAndPayment(core.getTierId(), paidCurr, paidAmt + cost));
                        }
                    }

                    BoundingBox3D finalBounds = result.territory() != null ? result.territory().bounds() : targetBounds;
                    scheduler.runAtEntity(player, () -> {
                        previewService.highlightForPlayer(player, finalBounds, 8);
                        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.3f);
                        messageService.send(player, "expand-success", Map.of(
                                "%territory%", core.getTerritoryName(),
                                "%direction%", direction.getDisplayLabel(),
                                "%blocks%", String.valueOf(blocks),
                                "%price%", economyService.formatPrice(currency, cost),
                                "%new_size%", finalBounds.getLengthX() + "x" + finalBounds.getHeightY() + "x" + finalBounds.getLengthZ()
                        ));
                    });
                });
    }

    public boolean isVerticalExpandAllowed(@NotNull TerritoryInfo territory, @Nullable CoreTier tier, @NotNull World world) {
        if (!configManager.isCustomExpandAllowVertical()) {
            return false;
        }
        if (tier != null && tier.ignoreY()) {
            return false;
        }
        BoundingBox3D b = territory.bounds();
        // 如果 Y 轴已经铺满整个世界高度，自动退回水平 4 向判定
        return !(b.getMinY() <= world.getMinHeight() && b.getMaxY() >= world.getMaxHeight() - 1);
    }

    /**
     * 按配置文件倍率乘积公式计算自定义扩展费用。
     */
    public double calculateCustomExpandCost(
            @NotNull BoundingBox3D currentBounds,
            @NotNull ExpandDirection direction,
            int blocks,
            @Nullable CoreTier tier
    ) {
        return calculateExpandCost(
                configManager.getCustomExpandFormula(),
                currentBounds,
                direction,
                blocks,
                configManager.getCustomExpandBasePrice(),
                configManager.getCustomExpandGlobalMultiplier(),
                tier != null ? tier.expandMultiplier() : 1.0
        );
    }

    public static double calculateExpandCost(
            @NotNull ExpandFormulaMode mode,
            @NotNull BoundingBox3D currentBounds,
            @NotNull ExpandDirection direction,
            int blocks,
            double basePrice,
            double globalMultiplier,
            double tierMultiplier
    ) {
        if (blocks <= 0 || basePrice <= 0) {
            return 0.0;
        }
        double productMultiplier = Math.max(0.0, globalMultiplier) * Math.max(0.0, tierMultiplier);
        return switch (mode) {
            case PER_BLOCK -> blocks * basePrice * productMultiplier;
            case PER_AREA -> {
                long span = currentBounds.getExpansionPerpendicularSpan(direction);
                yield blocks * span * basePrice * productMultiplier;
            }
        };
    }

    // =========================================================================
    // 6. 左键破坏确认与回收/退款
    // =========================================================================

    /**
     * 处理玩家左键直接挖掘领地核心方块。始终取消原版掉落以避免刷核心，由本方法统一接管确认与回收。
     */
    public void handleCoreBreakAttempt(@NotNull Player player, @NotNull PlacedCore core) {
        boolean isOwner = core.getOwnerUuid().equals(player.getUniqueId());
        boolean isAdminOverride = !isOwner && (player.hasPermission("territorialcore.break.other") || player.hasPermission("territorialcore.admin"));

        if (!isOwner && !isAdminOverride) {
            messageService.send(player, "break-not-owner", Map.of("%owner%", core.getOwnerName()));
            return;
        }

        CoreTier tier = configManager.getTier(core.getTierId());
        if (!isAdminOverride && tier != null && !tier.requiredBreakTools().isEmpty()) {
            Material handType = player.getInventory().getItemInMainHand().getType();
            if (!tier.requiredBreakTools().contains(handType.name())) {
                messageService.send(player, "break-wrong-tool", Map.of(
                        "%tools%", String.join(", ", tier.requiredBreakTools())
                ));
                return;
            }
        }

        int confirmSeconds = configManager.getBreakConfirmSeconds();
        if (confirmSeconds > 0) {
            PendingConfirm existing = pendingBreakConfirms.get(player.getUniqueId());
            long now = System.currentTimeMillis();
            if (existing == null || !existing.coreId().equals(core.getId()) || now > existing.expireAtMillis()) {
                pendingBreakConfirms.put(player.getUniqueId(), new PendingConfirm(core.getId(), now + confirmSeconds * 1000L));
                messageService.send(player, "break-confirm-prompt", Map.of(
                        "%territory%", core.getTerritoryName(),
                        "%seconds%", String.valueOf(confirmSeconds)
                ));
                return;
            }
            pendingBreakConfirms.remove(player.getUniqueId());
        }

        recycleAndRemoveCore(player, core, true);
    }

    /**
     * 回收/拆除领地核心并删除关联领地，按配置返还物品与退款。
     */
    public void recycleAndRemoveCore(@NotNull Player player, @NotNull PlacedCore core, boolean giveRewards) {
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        if (activeOperations.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            messageService.send(player, "operation-in-progress");
            return;
        }

        TerritoryProvider provider = getTerritoryProvider();
        Optional<TerritoryInfo> optTerritory = provider != null ? resolveTerritory(provider, core) : Optional.empty();
        CoreTier tier = configManager.getTier(core.getTierId());
        Location coreLoc = core.toLocation();

        Runnable finishLocalRemoval = () -> {
            activeOperations.remove(player.getUniqueId());
            repository.delete(core.getId());
            hologramManager.remove(core);
            displayManager.remove(core);
            if (coreLoc != null) {
                scheduler.runAtLocation(coreLoc, () -> customBlockHook.removeCoreBlock(coreLoc, player));
            }

            scheduler.runAtEntity(player, () -> {
                StringBuilder rewardSummary = new StringBuilder();
                if (giveRewards && tier != null) {
                    boolean refundedMoney = false;
                    if (tier.moneyBack() && core.getPaidAmount() > 0 && tier.refundRatio() > 0) {
                        CurrencyType paidCurr = CurrencyType.fromString(core.getPaidCurrency());
                        double refundAmount = core.getPaidAmount() * tier.refundRatio();
                        if (paidCurr != CurrencyType.FREE && refundAmount > 0 && economyService.deposit(player, paidCurr, refundAmount)) {
                            rewardSummary.append(economyService.format(paidCurr, refundAmount));
                            refundedMoney = true;
                        }
                    }
                    if (tier.returnItemOnRecycle()) {
                        // 如果已经按比例退还了货币，则返还的物品不再携带重复可退款金额，防止刷币
                        CurrencyType itemCurr = refundedMoney ? CurrencyType.FREE : CurrencyType.fromString(core.getPaidCurrency());
                        double itemAmt = refundedMoney ? 0.0 : core.getPaidAmount();
                        itemService.giveOrDrop(player, itemService.createTierCoreItem(tier, itemCurr, itemAmt, player));
                        if (!rewardSummary.isEmpty()) {
                            rewardSummary.append(" + ");
                        }
                        rewardSummary.append(tier.displayName());
                    }
                }

                Map<String, String> placeholders = configManager.buildCorePlaceholders(core, tier);
                placeholders.put("%reward%", rewardSummary.isEmpty() ? "无" : rewardSummary.toString());
                messageService.send(player, "recycle-success", placeholders);
            });
        };

        if (provider != null && optTerritory.isPresent()) {
            provider.deleteTerritory(player, optTerritory.get()).whenComplete((res, ex) -> {
                if (ex != null || (res != null && !res.success())) {
                    activeOperations.remove(player.getUniqueId());
                    String reason = (res != null && res.errorMessage() != null)
                            ? res.errorMessage()
                            : (ex != null ? ex.getMessage() : "删除领地失败");
                    scheduler.runAtEntity(player, () -> messageService.send(player, "recycle-failed", Map.of("%reason%", reason)));
                    return;
                }
                finishLocalRemoval.run();
            });
        } else {
            finishLocalRemoval.run();
        }
    }

    // =========================================================================
    // 7. 辅助管理能力（全息开关、传送、高亮、外部领地同步）
    // =========================================================================

    public void toggleHologram(@NotNull Player player, @NotNull PlacedCore core) {
        if (!canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        PlacedCore updated = core.withHologramEnabled(!core.isHologramEnabled());
        repository.save(updated);
        hologramManager.refresh(updated);
        messageService.send(player, updated.isHologramEnabled() ? "hologram-enabled" : "hologram-disabled",
                configManager.buildCorePlaceholders(updated, configManager.getTier(updated.getTierId())));
    }

    public void teleportToCore(@NotNull Player player, @NotNull PlacedCore core) {
        TerritoryProvider provider = getTerritoryProvider();
        Location fallback = core.toLocation();
        if (provider != null) {
            Optional<TerritoryInfo> territory = resolveTerritory(provider, core);
            if (territory.isPresent()) {
                provider.teleportPlayer(player, territory.get(), fallback).thenAccept(ok ->
                        scheduler.runAtEntity(player, () -> messageService.send(player,
                                Boolean.TRUE.equals(ok) ? "tp-success" : "tp-failed",
                                Map.of("%territory%", core.getTerritoryName()))));
                return;
            }
        }
        if (fallback != null) {
            player.teleportAsync(fallback.clone().add(0.5, 1.0, 0.5)).thenAccept(ok ->
                    scheduler.runAtEntity(player, () -> messageService.send(player,
                            Boolean.TRUE.equals(ok) ? "tp-success" : "tp-failed",
                            Map.of("%territory%", core.getTerritoryName()))));
        } else {
            messageService.send(player, "world-unloaded");
        }
    }

    public void highlightCoreTerritory(@NotNull Player player, @NotNull PlacedCore core) {
        TerritoryProvider provider = getTerritoryProvider();
        BoundingBox3D box = null;
        if (provider != null) {
            Optional<TerritoryInfo> territory = resolveTerritory(provider, core);
            if (territory.isPresent()) {
                box = territory.get().bounds();
            }
        }
        if (box == null) {
            Location loc = core.toLocation();
            CoreTier tier = configManager.getTier(core.getTierId());
            if (loc != null && tier != null) {
                box = BoundingBox3D.aroundCenter(loc, tier.sizeX(), tier.sizeY(), tier.sizeZ(), tier.ignoreY());
            }
        }
        if (box != null) {
            int seconds = configManager.getGuiHighlightSeconds();
            previewService.highlightForPlayer(player, box, seconds);
            messageService.send(player, "highlight-started", Map.of("%seconds%", String.valueOf(seconds)));
        }
    }

    /**
     * 当领地被外部原生指令删除时，同步清理对应核心方块、全息和数据库记录。
     */
    public void handleExternalTerritoryDeleted(@NotNull String territoryIdOrName) {
        Optional<PlacedCore> opt = repository.findByTerritoryId(territoryIdOrName);
        if (opt.isEmpty()) {
            opt = repository.findByTerritoryName(territoryIdOrName);
        }
        if (opt.isEmpty()) return;

        PlacedCore core = opt.get();
        repository.delete(core.getId());
        hologramManager.remove(core);
        displayManager.remove(core);
        Location loc = core.toLocation();
        if (loc != null) {
            scheduler.runAtLocation(loc, () -> customBlockHook.removeCoreBlock(loc, null));
        }
    }

    /**
     * 当领地被外部缩小时，清除该核心的退款基数，防止与前置插件自身退款组合刷币。
     */
    public void handleExternalTerritoryShrunk(@NotNull String territoryIdOrName) {
        if (!configManager.isPreventShrinkMoneyExploit()) {
            return;
        }
        Optional<PlacedCore> opt = repository.findByTerritoryId(territoryIdOrName);
        if (opt.isEmpty()) {
            opt = repository.findByTerritoryName(territoryIdOrName);
        }
        if (opt.isEmpty()) return;

        PlacedCore core = opt.get();
        if (core.getPaidAmount() > 0) {
            repository.save(core.withTierAndPayment(core.getTierId(), CurrencyType.FREE.name(), 0.0));
        }
    }

    public boolean canManage(@NotNull Player player, @NotNull PlacedCore core) {
        return core.getOwnerUuid().equals(player.getUniqueId())
                || player.hasPermission("territorialcore.break.other")
                || player.hasPermission("territorialcore.admin");
    }

    @NotNull
    public Optional<TerritoryInfo> resolveTerritory(@NotNull TerritoryProvider provider, @NotNull PlacedCore core) {
        Optional<TerritoryInfo> byId = provider.getTerritoryById(core.getTerritoryId());
        if (byId.isPresent()) {
            return byId;
        }
        return provider.getTerritoryByName(core.getTerritoryName());
    }

    @NotNull
    public String generateUniqueTerritoryName(@NotNull Player player, @NotNull CoreTier tier, @NotNull TerritoryProvider provider) {
        String template = configManager.getTerritoryNameTemplate();
        String safePlayer = player.getName().replaceAll("[^a-zA-Z0-9_]", "");
        if (safePlayer.isBlank()) safePlayer = "Player";

        for (int index = 1; index <= 9999; index++) {
            String candidate = template
                    .replace("%player%", safePlayer)
                    .replace("%tier%", tier.id())
                    .replace("%index%", String.valueOf(index))
                    .replaceAll("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]", "_");
            if (candidate.length() > 32) {
                candidate = candidate.substring(0, 32);
            }
            if (!provider.existsByName(candidate) && repository.findByTerritoryName(candidate).isEmpty()) {
                return candidate;
            }
        }
        return safePlayer + "_" + UUID.randomUUID().toString().substring(0, 6).toLowerCase(Locale.ROOT);
    }

    @Nullable
    private CoreTier matchClosestTier(@NotNull BoundingBox3D bounds) {
        int span = Math.max(bounds.getLengthX(), bounds.getLengthZ());
        CoreTier best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (CoreTier tier : configManager.getAllTiers()) {
            int tierSpan = Math.max(tier.sizeX(), tier.sizeZ());
            int diff = Math.abs(tierSpan - span);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = tier;
            }
        }
        return best;
    }

    @NotNull
    public List<PlacedCore> getPlayerCores(@NotNull UUID ownerUuid) {
        return repository.findByOwner(ownerUuid);
    }
}
