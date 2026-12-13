package dev.territorialcore.hologram;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.model.PlacedCore;
import eu.decentsoftware.holograms.api.DHAPI;
import eu.decentsoftware.holograms.api.holograms.Hologram;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DecentHolograms 软依赖全息实现。
 */
public final class DecentHologramsProvider implements HologramProvider {

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final Set<UUID> activeIds = ConcurrentHashMap.newKeySet();

    public DecentHologramsProvider(@NotNull ConfigManager configManager, @NotNull MessageService messageService) {
        this.configManager = configManager;
        this.messageService = messageService;
    }

    @Override
    @NotNull
    public String getName() {
        return "DecentHolograms";
    }

    private String holoName(@NotNull UUID coreId) {
        return "tcore_" + coreId.toString().replace("-", "");
    }

    @Override
    public void spawnOrUpdate(@NotNull PlacedCore core, @Nullable CoreTier tier) {
        Location base = core.toLocation();
        if (base == null || base.getWorld() == null) {
            return;
        }
        double offsetY = tier != null ? tier.hologramOffsetY() : configManager.getDefaultHologramOffsetY();
        Location target = base.clone().add(0.5, offsetY + 0.5, 0.5);

        List<String> rawLines = (tier != null && !tier.hologramLines().isEmpty())
                ? tier.hologramLines()
                : configManager.getMainConfig().getStringList("hologram.default-lines");
        if (rawLines.isEmpty()) {
            remove(core);
            return;
        }

        OfflinePlayer owner = Bukkit.getOfflinePlayer(core.getOwnerUuid());
        Map<String, String> placeholders = configManager.buildCorePlaceholders(core, tier);
        List<String> lines = new ArrayList<>(rawLines.size());
        for (String line : rawLines) {
            lines.add(messageService.toLegacySection(owner, line, placeholders));
        }

        String name = holoName(core.getId());
        Hologram existing = DHAPI.getHologram(name);
        if (existing != null) {
            DHAPI.moveHologram(existing, target);
            DHAPI.setHologramLines(existing, lines);
        } else {
            DHAPI.createHologram(name, target, false, lines);
        }
        activeIds.add(core.getId());
    }

    @Override
    public void remove(@NotNull PlacedCore core) {
        removeById(core.getId());
    }

    @Override
    public void removeById(@NotNull UUID coreId) {
        activeIds.remove(coreId);
        Hologram existing = DHAPI.getHologram(holoName(coreId));
        if (existing != null) {
            existing.delete();
        }
    }

    @Override
    public void removeAll() {
        for (UUID id : List.copyOf(activeIds)) {
            removeById(id);
        }
    }
}
