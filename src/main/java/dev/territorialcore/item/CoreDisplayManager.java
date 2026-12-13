package dev.territorialcore.item;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CoreVisualSpec;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.resource.ResourcePackManager;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.storage.CoreRepository;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 立体 3D 核心雕塑展示与动态悬浮旋转引擎（基于 Paper 1.21 ItemDisplay / BlockDisplay，Folia 区域线程安全）：
 * - 高清材质包模式：双层 ItemDisplay（静态祭坛底座 *_pedestal + GPU 插值平滑旋转悬浮晶核 *_crystal）
 * - 零资源包模式 (COMPOSITE_3D)：多部件阶梯神坛 BlockDisplay + 动态自转悬浮菱形晶核（永不黑紫）
 */
public final class CoreDisplayManager {

    private record AnimatedCrystal(UUID entityId, boolean isBlockDisplay) {
    }

    private final ConfigManager configManager;
    private final CoreItemService itemService;
    private final CustomBlockHook customBlockHook;
    private final ResourcePackManager resourcePackManager;
    private final PlatformScheduler scheduler;
    private final CoreRepository repository;
    private final NamespacedKey displayCoreKey;

    private final Map<UUID, List<UUID>> coreToEntities = new ConcurrentHashMap<>();
    private final Map<UUID, AnimatedCrystal> animatedCrystals = new ConcurrentHashMap<>();
    private final Map<UUID, Location> coreToLastLoc = new ConcurrentHashMap<>();

    private final AtomicInteger animationStep = new AtomicInteger(0);
    private ScheduledTask animationTask;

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
        stopAnimation();
        removeAll();
        for (PlacedCore core : repository.findAll()) {
            refresh(core);
        }
        startAnimation();
    }

    public void startAnimation() {
        stopAnimation();
        if (!configManager.isDisplayAnimationEnabled()) {
            return;
        }
        // 每 10 tick 推送一次变换，配合客户端 10 tick 硬件插值实现 60FPS 电影级丝滑旋转与呼吸悬浮
        this.animationTask = scheduler.runGlobalTimer(this::tickCrystalAnimations, 10L, 10L);
    }

    public void stopAnimation() {
        if (animationTask != null) {
            animationTask.cancel();
            animationTask = null;
        }
    }

    private void tickCrystalAnimations() {
        if (animatedCrystals.isEmpty()) return;
        int step = animationStep.incrementAndGet();
        float angleRad = (float) ((step * 18.0 % 360.0) * Math.PI / 180.0);
        float bobY = (float) (Math.sin(step * 0.45) * 0.055);

        for (Map.Entry<UUID, AnimatedCrystal> entry : animatedCrystals.entrySet()) {
            AnimatedCrystal crystal = entry.getValue();
            Entity entity = Bukkit.getEntity(crystal.entityId());
            if (!(entity instanceof Display display) || !display.isValid()) {
                continue;
            }
            scheduler.runAtEntity(display, () -> {
                if (!display.isValid()) return;
                display.setInterpolationDelay(0);
                display.setInterpolationDuration(10);
                if (crystal.isBlockDisplay()) {
                    // BlockDisplay 围绕自身几何中心旋转：将半边长 0.22 偏移抵消后平滑自转
                    float half = 0.21f;
                    float cos = (float) Math.cos(angleRad);
                    float sin = (float) Math.sin(angleRad);
                    float tx = -(half * cos + half * sin);
                    float tz = -(-half * sin + half * cos);
                    display.setTransformation(new Transformation(
                            new Vector3f(tx, -0.14f + bobY, tz),
                            new AxisAngle4f(angleRad, 0f, 1f, 0f),
                            new Vector3f(0.42f, 0.48f, 0.42f),
                            new AxisAngle4f(0.35f, 1f, 0f, 1f)
                    ));
                } else {
                    // ItemDisplay 原点就在方块中心，直接绕 Y 轴旋转 + 微幅呼吸浮动
                    display.setTransformation(new Transformation(
                            new Vector3f(0f, bobY, 0f),
                            new AxisAngle4f(angleRad, 0f, 1f, 0f),
                            new Vector3f(1.002f, 1.002f, 1.002f),
                            new AxisAngle4f(0f, 0f, 1f, 0f)
                    ));
                }
            });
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
        ItemStack pedestalItem = useComposite ? null : itemService.createDisplayItem(spec, "_pedestal");
        ItemStack crystalItem = useComposite ? null : itemService.createDisplayItem(spec, "_crystal");

        scheduler.runAtLocation(center, () -> {
            if (!center.isChunkLoaded()) {
                return;
            }
            cleanupEntitiesNear(core.getId(), center);

            List<UUID> spawnedIds = new ArrayList<>();
            if (useComposite) {
                // 零资源包多部件 3D 神坛雕塑：阶梯深板岩基座 + 四角发光能量柱 + 顶环 + 中心平滑自转晶核
                Material baseMat = Material.POLISHED_DEEPSLATE;
                Material accentMat = switch (tierIdLower) {
                    case "tier1" -> Material.DARK_PRISMARINE;
                    case "tier2" -> Material.PRISMARINE_BRICKS;
                    case "tier3" -> Material.GILDED_BLACKSTONE;
                    default -> Material.CRYING_OBSIDIAN;
                };
                Material crystalMat = switch (tierIdLower) {
                    case "tier1" -> Material.EMERALD_BLOCK;
                    case "tier2" -> Material.DIAMOND_BLOCK;
                    case "tier3" -> Material.GOLD_BLOCK;
                    default -> Material.AMETHYST_BLOCK;
                };
                Material lightMat = switch (tierIdLower) {
                    case "tier1" -> Material.SEA_LANTERN;
                    case "tier2" -> Material.SOUL_LANTERN;
                    case "tier3" -> Material.SHROOMLIGHT;
                    default -> Material.PEARLESCENT_FROGLIGHT;
                };

                // 双层阶梯基座
                spawnedIds.add(spawnBlockPart(center, baseMat, -0.50f, -0.50f, -0.50f, 1.00f, 0.16f, 1.00f, 0f, bright, core.getId()));
                spawnedIds.add(spawnBlockPart(center, accentMat, -0.40f, -0.34f, -0.40f, 0.80f, 0.10f, 0.80f, 0f, bright, core.getId()));
                // 四根转角细长立柱
                spawnedIds.add(spawnBlockPart(center, accentMat, -0.44f, -0.34f, -0.44f, 0.14f, 0.72f, 0.14f, 0f, bright, core.getId()));
                spawnedIds.add(spawnBlockPart(center, accentMat,  0.30f, -0.34f, -0.44f, 0.14f, 0.72f, 0.14f, 0f, bright, core.getId()));
                spawnedIds.add(spawnBlockPart(center, accentMat, -0.44f, -0.34f,  0.30f, 0.14f, 0.72f, 0.14f, 0f, bright, core.getId()));
                spawnedIds.add(spawnBlockPart(center, accentMat,  0.30f, -0.34f,  0.30f, 0.14f, 0.72f, 0.14f, 0f, bright, core.getId()));
                // 四角柱顶发光节点
                spawnedIds.add(spawnBlockPart(center, lightMat, -0.46f, 0.36f, -0.46f, 0.18f, 0.14f, 0.18f, 0f, true, core.getId()));
                spawnedIds.add(spawnBlockPart(center, lightMat,  0.28f, 0.36f, -0.46f, 0.18f, 0.14f, 0.18f, 0f, true, core.getId()));
                spawnedIds.add(spawnBlockPart(center, lightMat, -0.46f, 0.36f,  0.28f, 0.18f, 0.14f, 0.18f, 0f, true, core.getId()));
                spawnedIds.add(spawnBlockPart(center, lightMat,  0.28f, 0.36f,  0.28f, 0.18f, 0.14f, 0.18f, 0f, true, core.getId()));

                // 中心动态悬浮自转菱形能量晶核
                UUID crystalId = spawnBlockPart(center, crystalMat, -0.21f, -0.14f, -0.21f, 0.42f, 0.48f, 0.42f, (float) Math.toRadians(45), true, core.getId());
                spawnedIds.add(crystalId);
                animatedCrystals.put(core.getId(), new AnimatedCrystal(crystalId, true));
            } else {
                // 高清 32x32 立体 3D 雕塑模式：静态祭坛底座 + 独立动态悬浮旋转晶核
                ItemDisplay pedestal = spawnItemPart(center, pedestalItem, bright, core.getId());
                ItemDisplay crystal = spawnItemPart(center, crystalItem, true, core.getId());
                spawnedIds.add(pedestal.getUniqueId());
                spawnedIds.add(crystal.getUniqueId());
                animatedCrystals.put(core.getId(), new AnimatedCrystal(crystal.getUniqueId(), false));
            }

            coreToEntities.put(core.getId(), spawnedIds);
            coreToLastLoc.put(core.getId(), center);
        });
    }

    private ItemDisplay spawnItemPart(@NotNull Location center, @NotNull ItemStack item, boolean bright, @NotNull UUID coreId) {
        return center.getWorld().spawn(center, ItemDisplay.class, display -> {
            display.setItemStack(item);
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
            display.setViewRange(1.8f);
            display.setPersistent(false);
            display.getPersistentDataContainer().set(displayCoreKey, PersistentDataType.STRING, coreId.toString());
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
            display.setViewRange(1.8f);
            display.setPersistent(false);
            display.getPersistentDataContainer().set(displayCoreKey, PersistentDataType.STRING, coreId.toString());
        });
        return part.getUniqueId();
    }

    private void cleanupEntitiesNear(@NotNull UUID coreId, @NotNull Location near) {
        animatedCrystals.remove(coreId);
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
        animatedCrystals.remove(coreId);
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
        stopAnimation();
        for (UUID id : List.copyOf(coreToLastLoc.keySet())) {
            removeById(id);
        }
        for (UUID id : List.copyOf(coreToEntities.keySet())) {
            removeById(id);
        }
        animatedCrystals.clear();
    }
}
