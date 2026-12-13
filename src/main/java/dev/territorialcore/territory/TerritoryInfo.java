package dev.territorialcore.territory;

import dev.territorialcore.model.BoundingBox3D;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 统一的领地只读信息视图（屏蔽 Dominion 与 Residence 的底层 DTO 差异）。
 */
public record TerritoryInfo(
        @NotNull String id,
        @NotNull String name,
        @NotNull UUID ownerUuid,
        @NotNull String ownerName,
        @NotNull BoundingBox3D bounds,
        @NotNull String providerName
) {
    public boolean isOwner(@NotNull UUID uuid) {
        return ownerUuid.equals(uuid);
    }
}
