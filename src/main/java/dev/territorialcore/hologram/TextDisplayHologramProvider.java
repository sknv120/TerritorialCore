package dev.territorialcore.hologram;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.scheduler.PlatformScheduler;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TextDisplay;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 零依赖原版 Paper 1.21 TextDisplay 全息实现（完全兼容 Folia 区域线程）。
 */
public final class TextDisplayHologramProvider implements HologramProvider {

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final PlatformScheduler scheduler;
    private final NamespacedKey ownerCoreKey;

    private final Map<UUID, UUID> coreToEntity = new ConcurrentHashMap<>();
    private final Map<UUID, Location> coreToLastLoc = new ConcurrentHashMap<>();

    public TextDisplayHologramProvider(
            @NotNull Plugin plugin,
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull PlatformScheduler scheduler
    ) {
        this.configManager = configManager;
        this.messageService = messageService;
        this.scheduler = scheduler;
        this.ownerCoreKey = new NamespacedKey(plugin, "hologram_core_id");
    }

    @Override
    @NotNull
    public String getName() {
        return "TextDisplay";
    }

    @Override
    public void spawnOrUpdate(@NotNull PlacedCore core, @Nullable CoreTier tier) {
        Location base = core.toLocation();
        if (base == null || base.getWorld() == null) {
            return;
        }
        double offsetY = tier != null ? tier.hologramOffsetY() : configManager.getDefaultHologramOffsetY();
        Location targetLoc = base.clone().add(0.5, offsetY, 0.5);

        List<String> rawLines = (tier != null && !tier.hologramLines().isEmpty())
                ? tier.hologramLines()
                : configManager.getMainConfig().getStringList("hologram.default-lines");
        if (rawLines.isEmpty()) {
            remove(core);
            return;
        }

        OfflinePlayer owner = Bukkit.getOfflinePlayer(core.getOwnerUuid());
        Map<String, String> placeholders = configManager.buildCorePlaceholders(core, tier);
        Component combined = Component.empty();
        for (int i = 0; i < rawLines.size(); i++) {
            if (i > 0) {
                combined = combined.append(Component.newline());
            }
            combined = combined.append(messageService.parse(owner, rawLines.get(i), placeholders));
        }
        final Component finalText = combined;

        // 若核心移动了位置，先清理旧位置实体
        Location oldLoc = coreToLastLoc.get(core.getId());
        if (oldLoc != null && (!oldLoc.getWorld().equals(targetLoc.getWorld()) || oldLoc.distanceSquared(targetLoc) > 0.25)) {
            removeAt(core.getId(), oldLoc);
        }

        scheduler.runAtLocation(targetLoc, () -> {
            if (!targetLoc.isChunkLoaded()) {
                return;
            }
            TextDisplay existing = findTrackedDisplay(core.getId(), targetLoc);
            if (existing != null && existing.isValid()) {
                existing.text(finalText);
                coreToEntity.put(core.getId(), existing.getUniqueId());
                coreToLastLoc.put(core.getId(), targetLoc);
                return;
            }

            TextDisplay spawned = targetLoc.getWorld().spawn(targetLoc, TextDisplay.class, display -> {
                display.text(finalText);
                display.setBillboard(Display.Billboard.CENTER);
                display.setAlignment(TextDisplay.TextAlignment.CENTER);
                display.setSeeThrough(false);
                display.setShadowed(true);
                display.setDefaultBackground(false);
                display.setBackgroundColor(Color.fromARGB(110, 15, 23, 42));
                display.setPersistent(false);
                display.getPersistentDataContainer().set(ownerCoreKey, PersistentDataType.STRING, core.getId().toString());
            });
            coreToEntity.put(core.getId(), spawned.getUniqueId());
            coreToLastLoc.put(core.getId(), targetLoc);
        });
    }

    @Nullable
    private TextDisplay findTrackedDisplay(@NotNull UUID coreId, @NotNull Location near) {
        UUID entityId = coreToEntity.get(coreId);
        if (entityId != null) {
            Entity entity = Bukkit.getEntity(entityId);
            if (entity instanceof TextDisplay td && td.isValid()) {
                return td;
            }
        }
        String coreIdStr = coreId.toString();
        for (Entity entity : near.getWorld().getNearbyEntities(near, 1.5, 2.5, 1.5)) {
            if (entity instanceof TextDisplay td) {
                String tag = td.getPersistentDataContainer().get(ownerCoreKey, PersistentDataType.STRING);
                if (coreIdStr.equals(tag)) {
                    return td;
                }
            }
        }
        return null;
    }

    @Override
    public void remove(@NotNull PlacedCore core) {
        Location loc = coreToLastLoc.remove(core.getId());
        if (loc == null) {
            Location base = core.toLocation();
            if (base != null) {
                loc = base.clone().add(0.5, configManager.getDefaultHologramOffsetY(), 0.5);
            }
        }
        removeAt(core.getId(), loc);
    }

    @Override
    public void removeById(@NotNull UUID coreId) {
        Location loc = coreToLastLoc.remove(coreId);
        removeAt(coreId, loc);
    }

    private void removeAt(@NotNull UUID coreId, @Nullable Location loc) {
        UUID entityId = coreToEntity.remove(coreId);
        if (loc != null && loc.getWorld() != null) {
            String coreIdStr = coreId.toString();
            scheduler.runAtLocation(loc, () -> {
                if (entityId != null) {
                    Entity entity = Bukkit.getEntity(entityId);
                    if (entity != null && entity.isValid()) {
                        entity.remove();
                    }
                }
                if (loc.isChunkLoaded()) {
                    for (Entity entity : loc.getWorld().getNearbyEntities(loc, 1.5, 2.5, 1.5)) {
                        if (entity instanceof TextDisplay td) {
                            String tag = td.getPersistentDataContainer().get(ownerCoreKey, PersistentDataType.STRING);
                            if (coreIdStr.equals(tag)) {
                                td.remove();
                            }
                        }
                    }
                }
            });
        } else if (entityId != null) {
            Entity entity = Bukkit.getEntity(entityId);
            if (entity != null) {
                scheduler.runAtEntity(entity, entity::remove);
            }
        }
    }

    @Override
    public void removeAll() {
        for (UUID coreId : List.copyOf(coreToLastLoc.keySet())) {
            removeById(coreId);
        }
        for (UUID coreId : List.copyOf(coreToEntity.keySet())) {
            removeById(coreId);
        }
    }
}
