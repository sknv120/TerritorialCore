package dev.territorialcore.territory;

import dev.territorialcore.model.BoundingBox3D;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * 领地底层适配器统一接口（Dominion / Residence 双适配）。
 */
public interface TerritoryProvider {

    @NotNull
    String getName();

    boolean isAvailable();

    @NotNull
    Optional<TerritoryInfo> getTerritoryAt(@NotNull Location location);

    @NotNull
    Optional<TerritoryInfo> getTerritoryByName(@NotNull String name);

    @NotNull
    Optional<TerritoryInfo> getTerritoryById(@NotNull String id);

    boolean existsByName(@NotNull String name);

    /**
     * 检查目标三维区域是否与已有领地冲突。
     *
     * @param world             所在世界
     * @param box               目标范围
     * @param ignoreTerritoryId 忽略的领地 ID（用于原位升级扩容时排除自身），可为 null
     * @return 若存在冲突返回冲突领地名称，否则返回 null
     */
    @Nullable
    String findCollision(@NotNull World world, @NotNull BoundingBox3D box, @Nullable String ignoreTerritoryId);

    /**
     * 异步/安全创建领地，并自动应用默认 Flags 与传送点。
     */
    @NotNull
    CompletableFuture<TerritoryOperationResult> createTerritory(
            @NotNull Player owner,
            @NotNull String name,
            @NotNull World world,
            @NotNull BoundingBox3D bounds,
            @NotNull Location coreCenter,
            @NotNull Map<String, Boolean> defaultFlags
    );

    /**
     * 原位扩容领地至新的三维边界（用于领地核心升阶）。
     */
    @NotNull
    CompletableFuture<TerritoryOperationResult> resizeTerritory(
            @NotNull Player operator,
            @NotNull TerritoryInfo existing,
            @NotNull World world,
            @NotNull BoundingBox3D targetBounds
    );

    /**
     * 删除指定领地（跳过前置插件自身经济退款，由 TerritorialCore 统一处理）。
     */
    @NotNull
    CompletableFuture<TerritoryOperationResult> deleteTerritory(
            @NotNull Player operator,
            @NotNull TerritoryInfo territory
    );

    /**
     * 传送玩家至领地。
     */
    @NotNull
    CompletableFuture<Boolean> teleportPlayer(@NotNull Player player, @NotNull TerritoryInfo territory, @Nullable Location fallbackLocation);

    /**
     * 设置单个领地标志（供右键 GUI 快捷开关使用）。
     */
    @NotNull
    CompletableFuture<Boolean> setFlag(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String flagName, boolean value);

    /**
     * 查询单个领地标志当前布尔值（不存在则返回 null）。
     */
    @Nullable
    Boolean getFlag(@NotNull TerritoryInfo territory, @NotNull String flagName);

    /**
     * 重命名领地。
     */
    @NotNull
    CompletableFuture<TerritoryOperationResult> renameTerritory(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String newName);

    /**
     * 将玩家当前脚下位置设为领地传送点。
     */
    @NotNull
    CompletableFuture<Boolean> setTeleportLocation(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull Location location);

    /**
     * 修改领地进入/离开欢迎语。
     */
    @NotNull
    CompletableFuture<Boolean> setTerritoryMessage(@NotNull Player operator, @NotNull TerritoryInfo territory, boolean isEnter, @NotNull String message);

    /**
     * 添加信任领地成员。
     */
    @NotNull
    CompletableFuture<TerritoryOperationResult> addMember(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String targetPlayerName);

    /**
     * 移除领地成员。
     */
    @NotNull
    CompletableFuture<TerritoryOperationResult> removeMember(@NotNull Player operator, @NotNull TerritoryInfo territory, @NotNull String targetPlayerName);
}
