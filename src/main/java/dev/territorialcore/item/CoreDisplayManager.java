package dev.territorialcore.item;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CoreVisualSpec;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.resource.ResourcePackManager;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.storage.CoreRepository;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 原生 3D 自定义方块外观覆盖管理器（基于 Paper 1.21 ItemDisplay，零前置、Folia 区域线程安全）。
 * 当未启用 ItemsAdder / CraftEngine 接管该核心方块时，在核心精确坐标生成 1:1 自定义 3D 核心模型实体，
 * 搭配隐形碰撞底座彻底替代原版方块外观。
 */
public final class CoreDisplayManager {

    private final ConfigManager configManager;
    private final CoreItemService itemService;
    private final CustomBlockHook customBlockHook;
    private final ResourcePackManager resourcePackManager;
    private final PlatformScheduler scheduler;
    private final CoreRepository repository;
    private final NamespacedKey displayCoreKey;

    private final Map<UUID, List<UUID>> coreToEntities = new ConcurrentHashMap<>();
    private final Map<UUID, Location> coreToLastLoc = new ConcurrentHashMap<>();

    public CoreDisplayManager(
            @NotNull Plugin plugin,
            @NotNull ConfigManager configManager,
            @NotNull CoreItemService itemService,
            @NotNull CustomBlockHook customBlockHook,
            @NotNull ResourcePackManager resourcePackManager,
            @NotNull PlatformScheduler scheduler,
            @NotNull CoreRepository repository
    ) {
        this.configManager = configManager;
        this.itemService = itemService;
        this.customBlockHook = customBlockHook;
        this.resourcePackManager = resourcePackManager;
        this.scheduler = scheduler;
        this.repository = repository;
        this.displayCoreKey = new NamespacedKey(plugin, "visual_core_id");
    }

    public boolean shouldUseOverlay(@NotNull CoreVisualSpec spec) {
        if (!spec.displayOverlayEnabled()) {
            return false;
        }
        if (spec.hasCraftEngine() && customBlockHook.isCraftEngineEnabled()) {
            return false;
        }
        if (spec.hasItemsAdder() && customBlockHook.isItemsAdderEnabled()) {
            return false;
        }
        return true;
    }

    public void reloadAll() {
        removeAll();
        for (PlacedCore core : repository.findAll()) {
            refresh(core);
        }
    }

    public void refresh(@NotNull PlacedCore core) {
        CoreTier tier = configManager.getTier(core.getTierId());
        CoreVisualSpec spec = tier != null ? tier.visual() : configManager.getSupplementCoreVisual();
        if (!shouldUseOverlay(spec)) {
            remove(core);
            return;
        }

        Location base = core.toLocation();
        if (base == null || base.getWorld() == null) {
            return;
        }
        Location center = base.clone().add(0.5, 0.5, 0.5);
        ItemStack displayItem = itemService.createDisplayItem(spec);

        Location oldLoc = coreToLastLoc.get(core.getId());
        if (oldLoc != null && (!oldLoc.getWorld().equals(center.getWorld()) || oldLoc.distanceSquared(center) > 0.25)) {
            removeAt(core.getId(), oldLoc);
        }

        boolean bright = configManager.isDisplayOverlayRotateEnabled();
        String mode = configManager.getDisplayOverlayMode();
        boolean useComposite = switch (mode) {
            case "COMPOSITE_3D" -> true;
            case "CUSTOM_MODEL" -> !spec.hasItemModel();
            default -> !spec.hasItemModel() || !resourcePackManager.hasAnyLoadedPlayer();
        };
        String tierIdLower = core.getTierId().toLowerCase(Locale.ROOT);

        scheduler.runAtLocation(center, () -> {
            if (!center.isChunkLoaded()) {
                return;
            }
            cleanupEntitiesNear(core.getId(), center);

            List<UUID> spawnedIds = new ArrayList<>();
            if (useComposite) {
                // 零资源包绝不黑紫的 3D 拼接核心：深板岩基座 + 顶盖 + 中心45度旋转能量晶核
                Material frameMat = Material.POLISHED_DEEPSLATE;
                Material crystalMat = switch (tierIdLower) {
                    case "tier1" -> Material.EMERALD_BLOCK;
                    case "tier2" -> Material.DIAMOND_BLOCK;
                    case "tier3" -> Material.GOLD_BLOCK;
                    default -> Material.AMETHYST_BLOCK;
                };
                Material trimMat = switch (tierIdLower) {
                    case "tier1" -> Material.SEA_LANTERN;
                    case "tier2" -> Material.PRISMARINE_BRICKS;
                    case "tier3" -> Material.GILDED_BLACKSTONE;
                    default -> Material.CRYING_OBSIDIAN;
                };
                spawnedIds.add(spawnBlockPart(center, frameMat, -0.5f, -0.5f, -0.5f, 1.0f, 0.22f, 1.0f, 0f, bright, core.getId()));
                spawnedIds.add(spawnBlockPart(center, trimMat, -0.45f, 0.28f, -0.45f, 0.9f, 0.22f, 0.9f, 0f, bright, core.getId()));
                spawnedIds.add(spawnBlockPart(center, crystalMat, 0f, -0.22f, -0.35f, 0.5f, 0.5f, 0.5f, (float) Math.toRadians(45), bright, core.getId()));
            } else {
                ItemDisplay spawned = center.getWorld().spawn(center, ItemDisplay.class, display -> {
                    display.setItemStack(displayItem);
                    display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    display.setBillboard(Display.Billboard.FIXED);
                    display.setTransformation(new Transformation(
                            new Vector3f(0f, 0f, 0f),
                            new AxisAngle4f(0f, 0f, 1f, 0f),
                            new Vector3f(1.002f, 1.002f, 1.002f),
                            new AxisAngle4f(0f, 0f, 1f, 0f)
                    ));
                    if (bright) {
                        display.setBrightness(new Display.Brightness(15, 15));
                    }
                    display.setViewRange(1.5f);
                    display.setPersistent(false);
                    display.getPersistentDataContainer().set(displayCoreKey, PersistentDataType.STRING, core.getId().toString());
                });
                spawnedIds.add(spawned.getUniqueId());
            }

            coreToEntities.put(core.getId(), spawnedIds);
            coreToLastLoc.put(core.getId(), center);
        });
    }

    private UUID spawnBlockPart(
            @NotNull Location center,
            @NotNull Material material,
            float tx, float ty, float tz,
            float sx, float sy, float sz,
            float rotYRad,
            boolean bright,
            @NotNull UUID coreId
    ) {
        BlockDisplay part = center.getWorld().spawn(center, BlockDisplay.class, display -> {
            display.setBlock(material.createBlockData());
            display.setBillboard(Display.Billboard.FIXED);
            display.setTransformation(new Transformation(
                    new Vector3f(tx, ty, tz),
                    new AxisAngle4f(rotYRad, 0f, 1f, 0f),
                    new Vector3f(sx, sy, sz),
                    new AxisAngle4f(0f, 0f, 1f, 0f)
            ));
            if (bright) {
                display.setBrightness(new Display.Brightness(15, 15));
            }
            display.setViewRange(1.5f);
            display.setPersistent(false);
            display.getPersistentDataContainer().set(displayCoreKey, PersistentDataType.STRING, coreId.toString());
        });
        return part.getUniqueId();
    }

    private void cleanupEntitiesNear(@NotNull UUID coreId, @NotNull Location near) {
        List<UUID> tracked = coreToEntities.remove(coreId);
        if (tracked != null) {
            for (UUID eid : tracked) {
                Entity e = Bukkit.getEntity(eid);
                if (e != null && e.isValid()) {
                    e.remove();
                }
            }
        }
        String coreIdStr = coreId.toString();
        for (Entity entity : near.getWorld().getNearbyEntities(near, 1.5, 1.5, 1.5)) {
            if (entity instanceof Display d) {
                String tag = d.getPersistentDataContainer().get(displayCoreKey, PersistentDataType.STRING);
                if (coreIdStr.equals(tag)) {
                    d.remove();
                }
            }
        }
    }

    public void remove(@NotNull PlacedCore core) {
        Location loc = coreToLastLoc.remove(core.getId());
        if (loc == null) {
            Location base = core.toLocation();
            if (base != null) {
                loc = base.clone().add(0.5, 0.5, 0.5);
            }
        }
        removeAt(core.getId(), loc);
    }

    public void removeById(@NotNull UUID coreId) {
        Location loc = coreToLastLoc.remove(coreId);
        removeAt(coreId, loc);
    }

    private void removeAt(@NotNull UUID coreId, @Nullable Location loc) {
        List<UUID> tracked = coreToEntities.remove(coreId);
        if (loc != null && loc.getWorld() != null) {
            String coreIdStr = coreId.toString();
            scheduler.runAtLocation(loc, () -> {
                if (tracked != null) {
                    for (UUID eid : tracked) {
                        Entity e = Bukkit.getEntity(eid);
                        if (e != null && e.isValid()) {
                            e.remove();
                        }
                    }
                }
                if (loc.isChunkLoaded()) {
                    for (Entity entity : loc.getWorld().getNearbyEntities(loc, 1.5, 1.5, 1.5)) {
                        if (entity instanceof Display d) {
                            String tag = d.getPersistentDataContainer().get(displayCoreKey, PersistentDataType.STRING);
                            if (coreIdStr.equals(tag)) {
                                d.remove();
                            }
                        }
                    }
                }
            });
        } else if (tracked != null) {
            for (UUID eid : tracked) {
                Entity entity = Bukkit.getEntity(eid);
                if (entity != null) {
                    scheduler.runAtEntity(entity, entity::remove);
                }
            }
        }
    }

    public void removeAll() {
        for (UUID id : List.copyOf(coreToLastLoc.keySet())) {
            removeById(id);
        }
        for (UUID id : List.copyOf(coreToEntities.keySet())) {
            removeById(id);
        }
    }
}
