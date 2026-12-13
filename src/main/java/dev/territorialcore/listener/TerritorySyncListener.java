package dev.territorialcore.listener;

import cn.lunadeer.dominion.events.dominion.DominionDeleteEvent;
import cn.lunadeer.dominion.events.dominion.modify.DominionReSizeEvent;
import com.bekvon.bukkit.residence.event.ResidenceDeleteEvent;
import com.bekvon.bukkit.residence.event.ResidenceSizeChangeEvent;
import dev.territorialcore.service.CoreService;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

/**
 * 隔离式外部领地同步监听器：
 * 分别仅在 Dominion / Residence 启用时注册对应监听器，避免类加载错误；
 * 负责外部删除同步清理核心、外部缩地防刷退款。
 */
public final class TerritorySyncListener {

    private TerritorySyncListener() {
    }

    public static void registerIfAvailable(@NotNull Plugin plugin, @NotNull CoreService coreService) {
        if (Bukkit.getPluginManager().isPluginEnabled("Dominion")) {
            try {
                Bukkit.getPluginManager().registerEvents(new DominionSyncBridge(coreService), plugin);
            } catch (Throwable t) {
                plugin.getLogger().warning("注册 Dominion 同步监听器失败: " + t.getMessage());
            }
        }
        if (Bukkit.getPluginManager().isPluginEnabled("Residence")) {
            try {
                Bukkit.getPluginManager().registerEvents(new ResidenceSyncBridge(coreService), plugin);
            } catch (Throwable t) {
                plugin.getLogger().warning("注册 Residence 同步监听器失败: " + t.getMessage());
            }
        }
    }

    private static final class DominionSyncBridge implements Listener {
        private final CoreService coreService;

        private DominionSyncBridge(CoreService coreService) {
            this.coreService = coreService;
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onDominionDelete(@NotNull DominionDeleteEvent event) {
            coreService.handleExternalTerritoryDeleted(String.valueOf(event.getDominion().getId()));
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onDominionResize(@NotNull DominionReSizeEvent event) {
            if (event.getType() == DominionReSizeEvent.TYPE.CONTRACT) {
                coreService.handleExternalTerritoryShrunk(String.valueOf(event.getDominion().getId()));
            }
        }
    }

    private static final class ResidenceSyncBridge implements Listener {
        private final CoreService coreService;

        private ResidenceSyncBridge(CoreService coreService) {
            this.coreService = coreService;
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onResidenceDelete(@NotNull ResidenceDeleteEvent event) {
            if (event.getResidence() != null) {
                coreService.handleExternalTerritoryDeleted(event.getResidence().getName());
            }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onResidenceResize(@NotNull ResidenceSizeChangeEvent event) {
            if (event.getResidence() != null && event.getOldArea() != null && event.getNewArea() != null) {
                if (event.getNewArea().getSize() < event.getOldArea().getSize()) {
                    coreService.handleExternalTerritoryShrunk(event.getResidence().getName());
                }
            }
        }
    }
}
