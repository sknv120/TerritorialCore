package dev.territorialcore.service;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.model.BoundingBox3D;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.territory.TerritoryProvider;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 领地范围粒子预览与边界高亮服务（Folia 安全，所有粒子均在玩家 EntityScheduler 内绘制）。
 */
public final class ParticlePreviewService {

    private record ActiveHighlight(BoundingBox3D box, long expireAtMillis) {
    }

    private final ConfigManager configManager;
    private final CoreItemService itemService;
    private final PlatformScheduler scheduler;
    private final Supplier<TerritoryProvider> territoryProviderSupplier;

    private final Map<UUID, ActiveHighlight> highlights = new ConcurrentHashMap<>();
    private ScheduledTask loopTask;

    public ParticlePreviewService(
            @NotNull ConfigManager configManager,
            @NotNull CoreItemService itemService,
            @NotNull PlatformScheduler scheduler,
            @NotNull Supplier<TerritoryProvider> territoryProviderSupplier
    ) {
        this.configManager = configManager;
        this.itemService = itemService;
        this.scheduler = scheduler;
        this.territoryProviderSupplier = territoryProviderSupplier;
    }

    public void start() {
        stop();
        if (!configManager.isPreviewEnabled()) {
            return;
        }
        long period = configManager.getPreviewIntervalTicks();
        this.loopTask = scheduler.runGlobalTimer(this::tickAllPlayers, period, period);
    }

    public void stop() {
        if (loopTask != null) {
            loopTask.cancel();
            loopTask = null;
        }
        highlights.clear();
    }

    public void highlightForPlayer(@NotNull Player player, @NotNull BoundingBox3D box, int durationSeconds) {
        long expireAt = System.currentTimeMillis() + Math.max(1, durationSeconds) * 1000L;
        highlights.put(player.getUniqueId(), new ActiveHighlight(box, expireAt));
        scheduler.runAtEntity(player, () -> drawBoxOutline(player, box, configManager.getHighlightParticle()));
    }

    public void clearPlayer(@NotNull UUID playerId) {
        highlights.remove(playerId);
    }

    private void tickAllPlayers() {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            scheduler.runAtEntity(player, () -> {
                if (!player.isOnline()) return;

                // 1. 渲染 GUI 触发的边界高亮
                ActiveHighlight hl = highlights.get(player.getUniqueId());
                if (hl != null) {
                    if (now >= hl.expireAtMillis()) {
                        highlights.remove(player.getUniqueId());
                    } else if (player.getWorld().getName().equalsIgnoreCase(hl.box().getWorldName())) {
                        drawBoxOutline(player, hl.box(), configManager.getHighlightParticle());
                    }
                }

                // 2. 渲染手持核心的拟放置范围预览
                renderHeldCorePreview(player);
            });
        }
    }

    private void renderHeldCorePreview(@NotNull Player player) {
        if (configManager.isPreviewRequireSneak() && !player.isSneaking()) {
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (!itemService.isTierCoreItem(hand)) {
            hand = player.getInventory().getItemInOffHand();
            if (!itemService.isTierCoreItem(hand)) {
                return;
            }
        }
        CoreTier tier = configManager.getTier(itemService.getTierId(hand));
        if (tier == null) {
            return;
        }

        Location center = resolvePreviewCenter(player);
        World world = center.getWorld();
        if (world == null) return;

        BoundingBox3D box = BoundingBox3D.aroundCenter(center, tier.sizeX(), tier.sizeY(), tier.sizeZ(), tier.ignoreY());
        boolean conflict = isPreviewConflict(player, world, box);
        Particle particle = conflict ? configManager.getPreviewConflictParticle() : configManager.getPreviewValidParticle();
        drawBoxOutline(player, box, particle);
    }

    @NotNull
    private Location resolvePreviewCenter(@NotNull Player player) {
        Block target = player.getTargetBlockExact(6);
        if (target != null && !target.getType().isAir()) {
            return target.getLocation().add(0, 1, 0);
        }
        return player.getLocation().getBlock().getLocation();
    }

    private boolean isPreviewConflict(@NotNull Player player, @NotNull World world, @NotNull BoundingBox3D box) {
        if (!player.hasPermission("territorialcore.place.ignore")) {
            if (configManager.isWorldDisabled(world.getName())) {
                return true;
            }
            for (var region : configManager.getDisableRegions()) {
                if (region.box().intersects(box)) {
                    return true;
                }
            }
        }
        TerritoryProvider provider = territoryProviderSupplier.get();
        return provider != null && provider.findCollision(world, box, null) != null;
    }

    /**
     * 在玩家视距附近绘制领地边界框架粒子（水平框 + 四个角柱），限制单次粒子数避免客户端卡顿。
     */
    private void drawBoxOutline(@NotNull Player player, @NotNull BoundingBox3D box, @NotNull Particle particle) {
        World world = player.getWorld();
        if (!world.getName().equalsIgnoreCase(box.getWorldName())) {
            return;
        }
        double step = configManager.getPreviewParticleStep();
        double minX = box.getMinX();
        double maxX = box.getMaxX() + 1.0;
        double minZ = box.getMinZ();
        double maxZ = box.getMaxZ() + 1.0;

        double playerY = player.getLocation().getY();
        double baseY = Math.max(box.getMinY(), Math.min(box.getMaxY(), Math.floor(playerY) + 0.25));
        double topY = Math.min(box.getMaxY() + 1.0, baseY + 3.0);

        double maxDistSq = 64.0 * 64.0;
        Location pLoc = player.getLocation();

        // 水平底框与顶框
        for (double x = minX; x <= maxX; x += step) {
            spawnIfNear(player, pLoc, x, baseY, minZ, maxDistSq, particle);
            spawnIfNear(player, pLoc, x, baseY, maxZ, maxDistSq, particle);
            spawnIfNear(player, pLoc, x, topY, minZ, maxDistSq, particle);
            spawnIfNear(player, pLoc, x, topY, maxZ, maxDistSq, particle);
        }
        for (double z = minZ; z <= maxZ; z += step) {
            spawnIfNear(player, pLoc, minX, baseY, z, maxDistSq, particle);
            spawnIfNear(player, pLoc, maxX, baseY, z, maxDistSq, particle);
            spawnIfNear(player, pLoc, minX, topY, z, maxDistSq, particle);
            spawnIfNear(player, pLoc, maxX, topY, z, maxDistSq, particle);
        }
        // 四个角柱
        for (double y = baseY; y <= topY; y += step) {
            spawnIfNear(player, pLoc, minX, y, minZ, maxDistSq, particle);
            spawnIfNear(player, pLoc, maxX, y, minZ, maxDistSq, particle);
            spawnIfNear(player, pLoc, minX, y, maxZ, maxDistSq, particle);
            spawnIfNear(player, pLoc, maxX, y, maxZ, maxDistSq, particle);
        }
    }

    private void spawnIfNear(
            @NotNull Player player,
            @NotNull Location playerLoc,
            double x,
            double y,
            double z,
            double maxDistSq,
            @NotNull Particle particle
    ) {
        double dx = playerLoc.getX() - x;
        double dz = playerLoc.getZ() - z;
        if (dx * dx + dz * dz <= maxDistSq) {
            player.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0);
        }
    }
}
