package dev.territorialcore.territory;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.scheduler.PlatformScheduler;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Logger;

/**
 * 领地适配器工厂：根据 config.yml 偏好或自动检测初始化 Dominion / Residence 适配器。
 */
public final class TerritoryProviderFactory {

    private TerritoryProviderFactory() {
    }

    @Nullable
    public static TerritoryProvider create(
            @NotNull ConfigManager configManager,
            @NotNull PlatformScheduler scheduler,
            @NotNull Logger logger
    ) {
        String pref = configManager.getTerritoryProviderPreference();
        boolean hasDominion = Bukkit.getPluginManager().isPluginEnabled("Dominion");
        boolean hasResidence = Bukkit.getPluginManager().isPluginEnabled("Residence");

        if ("dominion".equals(pref)) {
            if (hasDominion) {
                return new DominionTerritoryProvider(logger);
            }
            logger.warning("config.yml 指定了 territory.provider=dominion，但服务端未启用 Dominion 插件！");
            return null;
        }

        if ("residence".equals(pref)) {
            if (hasResidence) {
                return new ResidenceTerritoryProvider(scheduler, logger);
            }
            logger.warning("config.yml 指定了 territory.provider=residence，但服务端未启用 Residence 插件！");
            return null;
        }

        // auto 模式：优先 Dominion（原生支持 Folia），其次 Residence
        if (hasDominion) {
            logger.info("自动检测到 Dominion，已启用 Dominion 领地适配层。");
            return new DominionTerritoryProvider(logger);
        }
        if (hasResidence) {
            logger.info("自动检测到 Residence，已启用 Residence 领地适配层。");
            return new ResidenceTerritoryProvider(scheduler, logger);
        }

        logger.severe("未检测到 Dominion 或 Residence 领地插件！请安装其中任意一个后重启服务端。");
        return null;
    }
}
