package dev.territorialcore.hologram;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.storage.CoreRepository;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.logging.Logger;

/**
 * 悬浮全息管理器：支持在原版 TextDisplay 与 DecentHolograms 之间自动选择或配置切换。
 */
public final class HologramManager {

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final MessageService messageService;
    private final PlatformScheduler scheduler;
    private final CoreRepository repository;
    private final Logger logger;

    private HologramProvider provider;

    public HologramManager(
            @NotNull Plugin plugin,
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull PlatformScheduler scheduler,
            @NotNull CoreRepository repository
    ) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.messageService = messageService;
        this.scheduler = scheduler;
        this.repository = repository;
        this.logger = plugin.getLogger();
    }

    public void init() {
        String pref = configManager.getHologramProviderPreference();
        boolean hasDh = Bukkit.getPluginManager().isPluginEnabled("DecentHolograms");

        if ("decentholograms".equals(pref) && hasDh) {
            this.provider = new DecentHologramsProvider(configManager, messageService);
        } else {
            // 默认及 auto 优先使用零依赖且 Folia 原生安全的 TextDisplay
            this.provider = new TextDisplayHologramProvider(plugin, configManager, messageService, scheduler);
        }
        logger.info("已启用悬浮全息引擎: " + provider.getName());
    }

    public void reloadAll() {
        if (provider != null) {
            provider.removeAll();
        }
        init();
        if (!configManager.isHologramEnabledByDefault()) {
            return;
        }
        for (PlacedCore core : repository.findAll()) {
            if (core.isHologramEnabled()) {
                refresh(core);
            }
        }
    }

    public void refresh(@NotNull PlacedCore core) {
        if (provider == null) return;
        if (!core.isHologramEnabled()) {
            provider.remove(core);
            return;
        }
        CoreTier tier = configManager.getTier(core.getTierId());
        provider.spawnOrUpdate(core, tier);
    }

    public void remove(@NotNull PlacedCore core) {
        if (provider != null) {
            provider.remove(core);
        }
    }

    public void removeById(@NotNull UUID coreId) {
        if (provider != null) {
            provider.removeById(coreId);
        }
    }

    public void shutdown() {
        if (provider != null) {
            provider.removeAll();
        }
    }

    @NotNull
    public String getActiveProviderName() {
        return provider != null ? provider.getName() : "None";
    }
}
