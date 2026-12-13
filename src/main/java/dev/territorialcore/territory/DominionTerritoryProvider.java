package dev.territorialcore.territory;

import cn.lunadeer.dominion.api.DominionAPI;
import cn.lunadeer.dominion.api.dtos.CuboidDTO;
import cn.lunadeer.dominion.api.dtos.DominionDTO;
import cn.lunadeer.dominion.api.dtos.MemberDTO;
import cn.lunadeer.dominion.api.dtos.PlayerDTO;
import cn.lunadeer.dominion.api.dtos.flag.EnvFlag;
import cn.lunadeer.dominion.api.dtos.flag.Flags;
import cn.lunadeer.dominion.api.dtos.flag.PriFlag;
import cn.lunadeer.dominion.events.dominion.modify.DominionReSizeEvent;
import cn.lunadeer.dominion.events.dominion.modify.DominionSetMessageEvent;
import cn.lunadeer.dominion.providers.DominionProvider;
import cn.lunadeer.dominion.providers.MemberProvider;
import cn.lunadeer.dominion.providers.TeleportProvider;
import dev.territorialcore.model.BoundingBox3D;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Dominion 领地插件适配层（原生支持 Paper & Folia）。
 * 注意：Dominion 的 CuboidDTO 上界为开区间 [pos1, pos2)，本适配器自动完成闭区间 <-> 半开区间换算。
 */
public final class DominionTerritoryProvider implements TerritoryProvider {

    private final Logger logger;

    public DominionTerritoryProvider(@NotNull Logger logger) {
        this.logger = logger;
    }

    @Override
    @NotNull
    public String getName() {
        return "Dominion";
    }

    @Override
    public boolean isAvailable() {
        try {
            return Bukkit.getPluginManager().isPluginEnabled("Dominion")
                    && DominionAPI.getInstance() != null
                    && DominionAPI.getDominionProvider() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private DominionAPI api() {
        return DominionAPI.getInstance();
    }

    private DominionProvider provider() {
        return DominionAPI.getDominionProvider();
    }

    private CuboidDTO toCuboid(@NotNull BoundingBox3D box) {
        return new CuboidDTO(
                box.getMinX(), box.getMinY(), box.getMinZ(),
                box.getMaxX() + 1, box.getMaxY() + 1, box.getMaxZ() + 1
        );
    }

    private BoundingBox3D toBox(@NotNull DominionDTO dto) {
        CuboidDTO c = dto.getCuboid();
        String worldName = dto.getWorld() != null ? dto.getWorld().getName() : dto.getWorldUid().toString();
        return new BoundingBox3D(
                worldName,
                c.x1(), c.y1(), c.z1(),
                Math.max(c.x1(), c.x2() - 1),
                Math.max(c.y1(), c.y2() - 1),
                Math.max(c.z1(), c.z2() - 1)
        );
    }

    private TerritoryInfo toInfo(@NotNull DominionDTO dto) {
        String ownerName = api().getPlayerName(dto.getOwner());
        return new TerritoryInfo(
                String.valueOf(dto.getId()),
                dto.getName(),
                dto.getOwner(),
                ownerName,
                toBox(dto),
                getName()
        );
    }

    @Nullable
    private DominionDTO resolveDto(@NotNull String idOrName) {
        DominionAPI api = api();
        if (api == null) return null;
        try {
            int numericId = Integer.parseInt(idOrName);
            DominionDTO byId = api.getDominion(numericId);
            if (byId != null) return byId;
        } catch (NumberFormatException ignored) {
        }
        return api.getDominion(idOrName);
    }

    @Override
    @NotNull
    public Optional<TerritoryInfo> getTerritoryAt(@NotNull Location location) {
        if (!isAvailable()) return Optional.empty();
        DominionDTO dto = api().getDominion(location);
        return dto == null ? Optional.empty() : Optional.of(toInfo(dto));
    }

    @Override
    @NotNull
    public Optional<TerritoryInfo> getTerritoryByName(@NotNull String name) {
        if (!isAvailable()) return Optional.empty();
        DominionDTO dto = api().getDominion(name);
        return dto == null ? Optional.empty() : Optional.of(toInfo(dto));
    }

    @Override
    @NotNull
    public Optional<TerritoryInfo> getTerritoryById(@NotNull String id) {
        if (!isAvailable()) return Optional.empty();
        DominionDTO dto = resolveDto(id);
        return dto == null ? Optional.empty() : Optional.of(toInfo(dto));
    }

    @Override
    public boolean existsByName(@NotNull String name) {
        return isAvailable() && api().getDominion(name) != null;
    }

    @Override
    @Nullable
    public String findCollision(@NotNull World world, @NotNull BoundingBox3D box, @Nullable String ignoreTerritoryId) {
        if (!isAvailable()) return null;
        CuboidDTO candidate = toCuboid(box);
        List<DominionDTO> all = api().getAllDominions();
        if (all == null) return null;
        for (DominionDTO dom : all) {
            if (dom == null) continue;
            if (!world.getUID().equals(dom.getWorldUid())) continue;
            if (ignoreTerritoryId != null && (ignoreTerritoryId.equals(String.valueOf(dom.getId())) || ignoreTerritoryId.equalsIgnoreCase(dom.getName()))) {
                continue;
            }
            if (dom.getCuboid().intersectWith(candidate)) {
                return dom.getName();
            }
        }
        return null;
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
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 插件未就绪"));
        }
        CuboidDTO cuboid = toCuboid(bounds);
        return provider()
                .createDominion(Bukkit.getConsoleSender(), name, owner.getUniqueId(), world, cuboid, null, true)
                .thenCompose(created -> {
                    if (created == null) {
                        return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 拒绝了领地创建（可能与其他领地冲突或名称非法）"));
                    }
                    Location safeTp = coreCenter.clone().add(0.5, 1.0, 0.5);
                    CompletableFuture<DominionDTO> chain = provider()
                            .setDominionTpLocation(Bukkit.getConsoleSender(), created, safeTp)
                            .exceptionally(ex -> created);

                    for (Map.Entry<String, Boolean> entry : defaultFlags.entrySet()) {
                        String flagKey = entry.getKey();
                        boolean flagVal = entry.getValue();
                        chain = chain.thenCompose(current -> applySingleFlag(current != null ? current : created, flagKey, flagVal));
                    }

                    return chain.thenApply(finalDto -> TerritoryOperationResult.ok(toInfo(finalDto != null ? finalDto : created)));
                })
                .exceptionally(ex -> {
                    logger.log(Level.WARNING, "创建 Dominion 领地时异常", ex);
                    return TerritoryOperationResult.fail("创建领地异常: " + ex.getMessage());
                });
    }

    private CompletableFuture<DominionDTO> applySingleFlag(@NotNull DominionDTO dto, @NotNull String flagName, boolean value) {
        EnvFlag env = Flags.getEnvFlag(flagName);
        if (env != null) {
            return provider().setDominionEnvFlag(Bukkit.getConsoleSender(), dto, env, value)
                    .exceptionally(ex -> dto);
        }
        PriFlag pri = Flags.getPreFlag(flagName);
        if (pri != null) {
            return provider().setDominionGuestFlag(Bukkit.getConsoleSender(), dto, pri, value)
                    .exceptionally(ex -> dto);
        }
        return CompletableFuture.completedFuture(dto);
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
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 插件未就绪"));
        }
        DominionDTO dto = resolveDto(existing.id());
        if (dto == null) {
            dto = api().getDominion(existing.name());
        }
        if (dto == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("找不到对应的 Dominion 领地"));
        }

        CuboidDTO current = dto.getCuboid();
        CuboidDTO target = toCuboid(targetBounds);

        int deltaEast = target.x2() - current.x2();
        int deltaWest = current.x1() - target.x1();
        int deltaSouth = target.z2() - current.z2();
        int deltaNorth = current.z1() - target.z1();
        int deltaUp = target.y2() - current.y2();
        int deltaDown = current.y1() - target.y1();

        CompletableFuture<DominionDTO> chain = CompletableFuture.completedFuture(dto);
        chain = appendResizeStep(chain, DominionReSizeEvent.DIRECTION.EAST, deltaEast);
        chain = appendResizeStep(chain, DominionReSizeEvent.DIRECTION.WEST, deltaWest);
        chain = appendResizeStep(chain, DominionReSizeEvent.DIRECTION.SOUTH, deltaSouth);
        chain = appendResizeStep(chain, DominionReSizeEvent.DIRECTION.NORTH, deltaNorth);
        chain = appendResizeStep(chain, DominionReSizeEvent.DIRECTION.UP, deltaUp);
        chain = appendResizeStep(chain, DominionReSizeEvent.DIRECTION.DOWN, deltaDown);

        final int domId = dto.getId();
        return chain.thenApply(updated -> {
            if (updated == null) {
                return TerritoryOperationResult.fail("Dominion 扩容失败（可能存在边界冲突或超出世界限制）");
            }
            DominionDTO fresh = api().getDominion(domId);
            return TerritoryOperationResult.ok(toInfo(fresh != null ? fresh : updated));
        }).exceptionally(ex -> {
            logger.log(Level.WARNING, "扩容 Dominion 领地时异常", ex);
            return TerritoryOperationResult.fail("扩容领地异常: " + ex.getMessage());
        });
    }

    private CompletableFuture<DominionDTO> appendResizeStep(
            @NotNull CompletableFuture<DominionDTO> chain,
            @NotNull DominionReSizeEvent.DIRECTION direction,
            int delta
    ) {
        if (delta == 0) {
            return chain;
        }
        DominionReSizeEvent.TYPE type = delta > 0 ? DominionReSizeEvent.TYPE.EXPAND : DominionReSizeEvent.TYPE.CONTRACT;
        int amount = Math.abs(delta);
        return chain.thenCompose(current -> {
            if (current == null) {
                return CompletableFuture.completedFuture(null);
            }
            return provider().resizeDominion(Bukkit.getConsoleSender(), current, type, direction, amount);
        });
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> deleteTerritory(@NotNull Player operator, @NotNull TerritoryInfo territory) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 插件未就绪"));
        }
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) {
            dto = api().getDominion(territory.name());
        }
        if (dto == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.ok(null));
        }
        return provider().deleteDominion(Bukkit.getConsoleSender(), dto, true, true)
                .thenApply(deleted -> deleted != null
                        ? TerritoryOperationResult.ok(null)
                        : TerritoryOperationResult.fail("Dominion 删除领地被取消"))
                .exceptionally(ex -> {
                    logger.log(Level.WARNING, "删除 Dominion 领地时异常", ex);
                    return TerritoryOperationResult.fail("删除领地异常: " + ex.getMessage());
                });
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> teleportPlayer(@NotNull Player player, @NotNull TerritoryInfo territory, @Nullable Location fallbackLocation) {
        if (isAvailable()) {
            DominionDTO dto = resolveDto(territory.id());
            if (dto == null) {
                dto = api().getDominion(territory.name());
            }
            if (dto != null && TeleportProvider.getInstance() != null) {
                return TeleportProvider.getInstance().teleport(player, dto)
                        .exceptionally(ex -> false);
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
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) {
            dto = api().getDominion(territory.name());
        }
        if (dto == null) {
            return CompletableFuture.completedFuture(false);
        }
        EnvFlag env = Flags.getEnvFlag(flagName);
        if (env != null) {
            return provider().setDominionEnvFlag(operator, dto, env, value).thenApply(res -> res != null);
        }
        PriFlag pri = Flags.getPreFlag(flagName);
        if (pri != null) {
            return provider().setDominionGuestFlag(operator, dto, pri, value).thenApply(res -> res != null);
        }
        return CompletableFuture.completedFuture(false);
    }

    @Override
    @Nullable
    public Boolean getFlag(@NotNull TerritoryInfo territory, @NotNull String flagName) {
        if (!isAvailable()) return null;
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) {
            dto = api().getDominion(territory.name());
        }
        if (dto == null) return null;

        EnvFlag env = Flags.getEnvFlag(flagName);
        if (env != null) {
            return dto.getEnvFlagValue(env);
        }
        PriFlag pri = Flags.getPreFlag(flagName);
        if (pri != null) {
            return dto.getGuestFlagValue(pri);
        }
        return null;
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> renameTerritory(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String newName) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 插件未就绪"));
        }
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) dto = api().getDominion(territory.name());
        if (dto == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("找不到对应的 Dominion 领地"));
        }
        return provider().renameDominion(operator, dto, newName)
                .thenApply(updated -> updated != null
                        ? TerritoryOperationResult.ok(toInfo(updated))
                        : TerritoryOperationResult.fail("Dominion 拒绝了改名（可能重名或含非法字符）"))
                .exceptionally(ex -> TerritoryOperationResult.fail("改名异常: " + ex.getMessage()));
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> setTeleportLocation(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull Location location) {
        if (!isAvailable()) return CompletableFuture.completedFuture(false);
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) dto = api().getDominion(territory.name());
        if (dto == null) return CompletableFuture.completedFuture(false);
        return provider().setDominionTpLocation(operator, dto, location)
                .thenApply(updated -> updated != null)
                .exceptionally(ex -> false);
    }

    @Override
    @NotNull
    public CompletableFuture<Boolean> setTerritoryMessage(@NotNull Player operator, @NotNull TerritoryInfo territory, boolean isEnter, @NotNull String message) {
        if (!isAvailable()) return CompletableFuture.completedFuture(false);
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) dto = api().getDominion(territory.name());
        if (dto == null) return CompletableFuture.completedFuture(false);
        DominionSetMessageEvent.TYPE type = isEnter ? DominionSetMessageEvent.TYPE.ENTER : DominionSetMessageEvent.TYPE.LEAVE;
        return provider().setDominionMessage(operator, dto, type, message)
                .thenApply(updated -> updated != null)
                .exceptionally(ex -> false);
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> addMember(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String targetPlayerName) {
        if (!isAvailable() || MemberProvider.getInstance() == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 成员服务未就绪"));
        }
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) dto = api().getDominion(territory.name());
        if (dto == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("找不到对应的 Dominion 领地"));
        }
        PlayerDTO target = api().getPlayer(targetPlayerName);
        if (target == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("找不到玩家记录（对方需至少进过一次服务器）: " + targetPlayerName));
        }
        return MemberProvider.getInstance().addMember(operator, dto, target)
                .thenApply(member -> member != null
                        ? TerritoryOperationResult.ok(territory)
                        : TerritoryOperationResult.fail("添加成员失败（可能已是成员或权限不足）"))
                .exceptionally(ex -> TerritoryOperationResult.fail("添加成员异常: " + ex.getMessage()));
    }

    @Override
    @NotNull
    public CompletableFuture<TerritoryOperationResult> removeMember(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String targetPlayerName) {
        if (!isAvailable() || MemberProvider.getInstance() == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("Dominion 成员服务未就绪"));
        }
        DominionDTO dto = resolveDto(territory.id());
        if (dto == null) dto = api().getDominion(territory.name());
        if (dto == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("找不到对应的 Dominion 领地"));
        }
        PlayerDTO target = api().getPlayer(targetPlayerName);
        if (target == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("找不到玩家记录: " + targetPlayerName));
        }
        MemberDTO existing = api().getMember(dto, target.getUuid());
        if (existing == null) {
            return CompletableFuture.completedFuture(TerritoryOperationResult.fail("该玩家不是此领地成员: " + targetPlayerName));
        }
        return MemberProvider.getInstance().removeMember(operator, dto, existing)
                .thenApply(removed -> removed != null
                        ? TerritoryOperationResult.ok(territory)
                        : TerritoryOperationResult.fail("移除成员失败"))
                .exceptionally(ex -> TerritoryOperationResult.fail("移除成员异常: " + ex.getMessage()));
    }
}
