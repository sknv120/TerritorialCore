package dev.territorialcore.territory;

import com.bekvon.bukkit.residence.Residence;
import com.bekvon.bukkit.residence.protection.ClaimedResidence;
import com.bekvon.bukkit.residence.protection.CuboidArea;
import com.bekvon.bukkit.residence.protection.FlagPermissions;
import com.bekvon.bukkit.residence.protection.ResidenceManager;
import dev.territorialcore.model.BoundingBox3D;
import dev.territorialcore.scheduler.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Residence 领地插件适配层。
 * 通过 PlatformScheduler 将 Residence API 写操作调度到对应区域/全局线程执行，保证安全性。
 */
public final class ResidenceTerritoryProvider implements TerritoryProvider {

    private final PlatformScheduler scheduler;
    private final Logger logger;

    public ResidenceTerritoryProvider(@NotNull PlatformScheduler scheduler, @NotNull Logger logger) {
        this.scheduler = scheduler;
        this.logger = logger;
    }

    @Override
    @NotNull
    public String getName() {
        return "Residence";
    }

    @Override
    public boolean isAvailable() {
        try {
            return Bukkit.getPluginManager().isPluginEnabled("Residence")
                    && Residence.getInstance() != null
                    && Residence.getInstance().getResidenceManager() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private ResidenceManager manager() {
        return Residence.getInstance().getResidenceManager();
    }

    @NotNull
    private TerritoryInfo toInfo(@NotNull ClaimedResidence res) {
        CuboidArea area = res.getMainArea();
        BoundingBox3D bounds;
        if (area != null && area.getLowLocation() != null && area.getHighLocation() != null && area.getWorld() != null) {
            Location low = area.getLowLocation();
            Location high = area.getHighLocation();
            bounds = new BoundingBox3D(
                    area.getWorld().getName(),
                    low.getBlockX(), low.getBlockY(), low.getBlockZ(),
                    high.getBlockX(), high.getBlockY(), high.getBlockZ()
            );
        } else {
            bounds = new BoundingBox3D(res.getWorldName(), 0, 0, 0, 0, 0, 0);
        }
        UUID ownerUuid = res.getOwnerUUID();
        if (ownerUuid == null) {
            ownerUuid = new UUID(0L, 0L);
        }
        return new TerritoryInfo(
                res.getName(),
                res.getName(),
                ownerUuid,
                res.getOwner(),
                bounds,
                getName()
        );
    }

    @Override
    @NotNull
    public Optional<TerritoryInfo> getTerritoryAt(@NotNull Location location) {
        if (!isAvailable()) return Optional.empty();
        ClaimedResidence res = manager().getByLoc(location);
        return res == null ? Optional.empty() : Optional.of(toInfo(res));
    }

    @Override
    @NotNull
    public Optional<TerritoryInfo> getTerritoryByName(@NotNull String name) {
        if (!isAvailable()) return Optional.empty();
        ClaimedResidence res = manager().getByName(name);
        return res == null ? Optional.empty() : Optional.of(toInfo(res));
    }

    @Override
    @NotNull
    public Optional<TerritoryInfo> getTerritoryById(@NotNull String id) {
        return getTerritoryByName(id);
    }

    @Override
    public boolean existsByName(@NotNull String name) {
        return isAvailable() && manager().getByName(name) != null;
    }

    @Override
    @Nullable
    public String findCollision(@NotNull World world, @NotNull BoundingBox3D box, @Nullable String ignoreTerritoryId) {
        if (!isAvailable()) return null;
        CuboidArea area = new CuboidArea(box.getMinLocation(world), box.getMaxLocation(world));
        String collision = manager().checkAreaCollision(area, null);
        if (collision != null && ignoreTerritoryId != null && collision.equalsIgnoreCase(ignoreTerritoryId)) {
            return null;
        }
        return collision;
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> createTerritory(
            @NotNull Player owner,
            @NotNull String name,
            @NotNull World world,
            @NotNull BoundingBox3D bounds,
            @NotNull Location coreCenter,
            @NotNull Map<String, Boolean> defaultFlags
    ) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Residence 插件未就绪"));
        }
        CompletableFuture<TerritoryOperationResult> future = new CompletableFuture<>();
        scheduler.runAtLocation(coreCenter, () -> {
            try {
                CuboidArea area = new CuboidArea(bounds.getMinLocation(world), bounds.getMaxLocation(world));
                boolean ok = manager().addResidence(owner, owner.getName(), owner.getUniqueId(), name, area, true, false);
                if (!ok) {
                    future.complete(TerritoryOperationResult.fail("Residence 拒绝了领地创建（可能与其他领地冲突或名称非法）"));
                    return;
                }
                ClaimedResidence created = manager().getByName(name);
                if (created == null) {
                    future.complete(TerritoryOperationResult.fail("Residence 领地创建后未能检索到记录"));
                    return;
                }
                for (Map.Entry<String, Boolean> entry : defaultFlags.entrySet()) {
                    FlagPermissions.FlagState state = entry.getValue()
                            ? FlagPermissions.FlagState.TRUE
                            : FlagPermissions.FlagState.FALSE;
                    created.getPermissions().setFlag(entry.getKey(), state);
                }
                future.complete(TerritoryOperationResult.ok(toInfo(created)));
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "创建 Residence 领地时异常", ex);
                future.complete(TerritoryOperationResult.fail("创建领地异常: " + ex.getMessage()));
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> resizeTerritory(
            @NotNull Player operator,
            @NotNull TerritoryInfo existing,
            @NotNull World world,
            @NotNull BoundingBox3D targetBounds
    ) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Residence 插件未就绪"));
        }
        CompletableFuture<TerritoryOperationResult> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(existing.name());
                if (res == null) {
                    future.complete(TerritoryOperationResult.fail("找不到对应的 Residence 领地"));
                    return;
                }
                CuboidArea newArea = new CuboidArea(targetBounds.getMinLocation(world), targetBounds.getMaxLocation(world));
                String areaName = res.getMainAreaName();
                boolean replaced = res.replaceArea(operator, newArea, areaName != null ? areaName : "main", true);
                if (!replaced) {
                    future.complete(TerritoryOperationResult.fail("Residence 扩容失败（可能存在边界冲突）"));
                    return;
                }
                future.complete(TerritoryOperationResult.ok(toInfo(res)));
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "扩容 Residence 领地时异常", ex);
                future.complete(TerritoryOperationResult.fail("扩容领地异常: " + ex.getMessage()));
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> deleteTerritory(@NotNull Player operator, @NotNull TerritoryInfo territory) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Residence 插件未就绪"));
        }
        CompletableFuture<TerritoryOperationResult> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(territory.name());
                if (res != null) {
                    manager().removeResidence(operator, res, true);
                }
                future.complete(TerritoryOperationResult.ok(null));
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "删除 Residence 领地时异常", ex);
                future.complete(TerritoryOperationResult.fail("删除领地异常: " + ex.getMessage()));
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> teleportPlayer(@NotNull Player player, @NotNull TerritoryInfo territory, @Nullable Location fallbackLocation) {
        if (isAvailable()) {
            ClaimedResidence res = manager().getByName(territory.name());
            if (res != null) {
                CompletableFuture<Boolean> future = new CompletableFuture<>();
                scheduler.runAtEntity(player, () -> {
                    try {
                        res.tpToResidence(player, player, true);
                        future.complete(true);
                    } catch (Throwable ex) {
                        future.complete(false);
                    }
                });
                return future;
            }
        }
        if (fallbackLocation != null) {
            return player.teleportAsync(fallbackLocation.clone().add(0.5, 1.0, 0.5));
        }
        return CompletableFuture.completedFuture(false);
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> setFlag(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String flagName, boolean value) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(false);
        }
        ClaimedResidence res = manager().getByName(territory.name());
        if (res == null) {
            return CompletableFuture.completedFuture(false);
        }
        FlagPermissions.FlagState state = value ? FlagPermissions.FlagState.TRUE : FlagPermissions.FlagState.FALSE;
        boolean result = res.getPermissions().setFlag(flagName, state);
        return CompletableFuture.completedFuture(result);
    }

    @Override
    @Nullable
    public Boolean getFlag(@NotNull TerritoryInfo territory, @NotNull String flagName) {
        if (!isAvailable()) return null;
        ClaimedResidence res = manager().getByName(territory.name());
        if (res == null) return null;
        return res.getPermissions().has(flagName, false);
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> renameTerritory(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String newName) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Residence 插件未就绪"));
        }
        CompletableFuture<TerritoryOperationResult> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(territory.name());
                if (res == null) {
                    future.complete(TerritoryOperationResult.fail("找不到对应的 Residence 领地"));
                    return;
                }
                boolean ok = manager().renameResidence(operator, res, newName, true);
                if (!ok) {
                    future.complete(TerritoryOperationResult.fail("Residence 拒绝了改名（可能重名或名称含非法字符）"));
                    return;
                }
                ClaimedResidence renamed = manager().getByName(newName);
                future.complete(TerritoryOperationResult.ok(renamed != null ? toInfo(renamed) : new TerritoryInfo(
                        newName, newName, territory.ownerUuid(), territory.ownerName(), territory.bounds(), getName()
                )));
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "Residence 领地改名异常", ex);
                future.complete(TerritoryOperationResult.fail("改名异常: " + ex.getMessage()));
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> setTeleportLocation(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull Location location) {
        if (!isAvailable()) return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(territory.name());
                if (res == null) {
                    future.complete(false);
                    return;
                }
                res.setTpLoc(operator, true);
                future.complete(true);
            } catch (Throwable ex) {
                future.complete(false);
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> setTerritoryMessage(@NotNull Player operator, @NotNull TerritoryInfo territory, boolean isEnter, @NotNull String message) {
        if (!isAvailable()) return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(territory.name());
                if (res == null) {
                    future.complete(false);
                    return;
                }
                if (isEnter) {
                    res.setEnterMessage(message);
                } else {
                    res.setLeaveMessage(message);
                }
                future.complete(true);
            } catch (Throwable ex) {
                future.complete(false);
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> addMember(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String targetPlayerName) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Residence 插件未就绪"));
        }
        CompletableFuture<TerritoryOperationResult> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(territory.name());
                if (res == null) {
                    future.complete(TerritoryOperationResult.fail("找不到对应的 Residence 领地"));
                    return;
                }
                boolean ok = res.getPermissions().setPlayerFlag(operator, targetPlayerName, "trusted", "true", true, false);
                future.complete(ok
                        ? TerritoryOperationResult.ok(territory)
                        : TerritoryOperationResult.fail("添加信任成员失败，请确认玩家名拼写正确"));
            } catch (Throwable ex) {
                future.complete(TerritoryOperationResult.fail("添加成员异常: " + ex.getMessage()));
            }
        });
        return future;
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> removeMember(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String targetPlayerName) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Residence 插件未就绪"));
        }
        CompletableFuture<TerritoryOperationResult> future = new CompletableFuture<>();
        scheduler.runAtEntity(operator, () -> {
            try {
                ClaimedResidence res = manager().getByName(territory.name());
                if (res == null) {
                    future.complete(TerritoryOperationResult.fail("找不到对应的 Residence 领地"));
                    return;
                }
                boolean ok = res.getPermissions().removeAllPlayerFlags(operator, targetPlayerName, true);
                future.complete(ok
                        ? TerritoryOperationResult.ok(territory)
                        : TerritoryOperationResult.fail("移除成员权限失败（该玩家可能不在信任名单中）"));
            } catch (Throwable ex) {
                future.complete(TerritoryOperationResult.fail("移除成员异常: " + ex.getMessage()));
            }
        });
        return future;
    }
}
