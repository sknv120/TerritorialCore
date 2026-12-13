package dev.territorialcore.scheduler;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Paper / Folia 统一调度器封装。
 * 使用 Paper 1.20+ 内置的 RegionScheduler / EntityScheduler / GlobalRegionScheduler / AsyncScheduler，
 * 在 Paper 与 Folia 服务端均可线程安全运行。
 */
public final class PlatformScheduler {

    private final Plugin plugin;

    public PlatformScheduler(@NotNull Plugin plugin) {
        this.plugin = plugin;
    }

    public void runAsync(@NotNull Runnable task) {
        Bukkit.getAsyncScheduler().runNow(plugin, scheduled -> task.run());
    }

    public ScheduledTask runAsyncTimer(@NotNull Runnable task, long initialDelayMillis, long periodMillis) {
        return Bukkit.getAsyncScheduler().runAtFixedRate(
                plugin,
                scheduled -> task.run(),
                Math.max(1L, initialDelayMillis),
                Math.max(1L, periodMillis),
                TimeUnit.MILLISECONDS
        );
    }

    public void runGlobal(@NotNull Runnable task) {
        if (!plugin.isEnabled()) {
            task.run();
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(plugin, task);
    }

    public ScheduledTask runGlobalTimer(@NotNull Runnable task, long initialDelayTicks, long periodTicks) {
        return Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                plugin,
                scheduled -> task.run(),
                Math.max(1L, initialDelayTicks),
                Math.max(1L, periodTicks)
        );
    }

    public void runAtLocation(@NotNull Location location, @NotNull Runnable task) {
        if (!plugin.isEnabled()) {
            task.run();
            return;
        }
        if (location.getWorld() == null) {
            runGlobal(task);
            return;
        }
        Bukkit.getRegionScheduler().execute(plugin, location, task);
    }

    public void runAtLocationLater(@NotNull Location location, @NotNull Runnable task, long delayTicks) {
        if (!plugin.isEnabled()) {
            task.run();
            return;
        }
        if (location.getWorld() == null) {
            Bukkit.getGlobalRegionScheduler().runDelayed(plugin, scheduled -> task.run(), Math.max(1L, delayTicks));
            return;
        }
        Bukkit.getRegionScheduler().runDelayed(plugin, location, scheduled -> task.run(), Math.max(1L, delayTicks));
    }

    public void runAtEntity(@NotNull Entity entity, @NotNull Runnable task) {
        if (!plugin.isEnabled()) {
            task.run();
            return;
        }
        entity.getScheduler().run(plugin, scheduled -> task.run(), null);
    }

    public void runAtEntityLater(@NotNull Entity entity, @NotNull Runnable task, long delayTicks) {
        if (!plugin.isEnabled()) {
            task.run();
            return;
        }
        entity.getScheduler().runDelayed(plugin, scheduled -> task.run(), null, Math.max(1L, delayTicks));
    }

    public ScheduledTask runAtEntityTimer(@NotNull Entity entity, @NotNull Consumer<ScheduledTask> task, long delayTicks, long periodTicks) {
        return entity.getScheduler().runAtFixedRate(
                plugin,
                task,
                null,
                Math.max(1L, delayTicks),
                Math.max(1L, periodTicks)
        );
    }

    public void cancelAll() {
        Bukkit.getAsyncScheduler().cancelTasks(plugin);
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
    }
}
