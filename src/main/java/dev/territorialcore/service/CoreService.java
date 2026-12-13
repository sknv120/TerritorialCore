package dev.territorialcore.service;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CurrencyType;
import dev.territorialcore.config.DisableRegion;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.hologram.HologramManager;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.item.CustomBlockHook;
import dev.territorialcore.model.BoundingBox3D;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.storage.CoreRepository;
import dev.territorialcore.territory.TerritoryInfo;
import dev.territorialcore.territory.TerritoryProvider;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final CoreRepository repository;
    private final EconomyService economyService;
    private final CoreItemService itemService;
    private final CustomBlockHook customBlockHook;
    private final HologramManager hologramManager;
    private final ActionExecutor actionExecutor;
    private final ParticlePreviewService previewService;
    private final PlatformScheduler scheduler;
    private final Supplier<TerritoryProvider> territoryProviderSupplier;

    private final Map<UUID, PendingConfirm> pendingBreakConfirms = new ConcurrentHashMap<>();
    private final Map<UUID, PendingMove> pendingMoves = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> activeOperations = new ConcurrentHashMap<>();

    public CoreService(
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull CoreRepository repository,
            @NotNull EconomyService economyService,
            @NotNull CoreItemService itemService,
            @NotNull CustomBlockHook customBlockHook,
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

    public void clearPlayerSession(@NotNull UUID playerId) {
        pendingBreakConfirms.remove(playerId);
        pendingMoves.remove(playerId);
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
                        "%price%", economyService.format(currency, price),
                        "%balance%", economyService.format(currency, economyService.getBalance(player, currency))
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
                    if (core.isHologramEnabled()) {
                        hologramManager.refresh(core);
                    }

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
        if (core.isHologramEnabled()) {
            hologramManager.refresh(core);
        }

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
        BoundingBox3D targetBounds = BoundingBox3D.aroundCenter(coreLoc, nextTier.sizeX(), nextTier.sizeY(), nextTier.sizeZ(), nextTier.ignoreY());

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
                        "%price%", economyService.format(upgradeCurrency, upgradePrice),
                        "%balance%", economyService.format(upgradeCurrency, economyService.getBalance(player, upgradeCurrency))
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
