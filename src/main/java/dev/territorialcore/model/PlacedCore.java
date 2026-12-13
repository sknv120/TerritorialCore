package dev.territorialcore.model;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 已放置的领地核心实体数据记录。
 */
public final class PlacedCore {

    private final UUID id;
    private final String territoryId;
    private final String territoryName;
    private final String providerName;
    private final UUID ownerUuid;
    private final String ownerName;
    private final String tierId;
    private final String worldName;
    private final int x;
    private final int y;
    private final int z;
    private final boolean hologramEnabled;
    private final String paidCurrency;
    private final double paidAmount;
    private final long createdAt;

    public PlacedCore(
            @NotNull UUID id,
            @NotNull String territoryId,
            @NotNull String territoryName,
            @NotNull String providerName,
            @NotNull UUID ownerUuid,
            @NotNull String ownerName,
            @NotNull String tierId,
            @NotNull String worldName,
            int x,
            int y,
            int z,
            boolean hologramEnabled,
            @NotNull String paidCurrency,
            double paidAmount,
            long createdAt
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.territoryId = Objects.requireNonNull(territoryId, "territoryId");
        this.territoryName = Objects.requireNonNull(territoryName, "territoryName");
        this.providerName = Objects.requireNonNull(providerName, "providerName");
        this.ownerUuid = Objects.requireNonNull(ownerUuid, "ownerUuid");
        this.ownerName = Objects.requireNonNull(ownerName, "ownerName");
        this.tierId = Objects.requireNonNull(tierId, "tierId");
        this.worldName = Objects.requireNonNull(worldName, "worldName");
        this.x = x;
        this.y = y;
        this.z = z;
        this.hologramEnabled = hologramEnabled;
        this.paidCurrency = Objects.requireNonNull(paidCurrency, "paidCurrency");
        this.paidAmount = Math.max(0.0, paidAmount);
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getTerritoryId() {
        return territoryId;
    }

    public String getTerritoryName() {
        return territoryName;
    }

    public String getProviderName() {
        return providerName;
    }

    public UUID getOwnerUuid() {
        return ownerUuid;
    }

    public String getOwnerName() {
        return ownerName;
    }

    public String getTierId() {
        return tierId;
    }

    public String getWorldName() {
        return worldName;
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public int getZ() {
        return z;
    }

    public boolean isHologramEnabled() {
        return hologramEnabled;
    }

    public String getPaidCurrency() {
        return paidCurrency;
    }

    public double getPaidAmount() {
        return paidAmount;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    @NotNull
    public String getBlockKey() {
        return blockKey(worldName, x, y, z);
    }

    @NotNull
    public static String blockKey(@NotNull String worldName, int x, int y, int z) {
        return worldName.toLowerCase() + ":" + x + ":" + y + ":" + z;
    }

    @NotNull
    public static String blockKey(@NotNull Location location) {
        World world = Objects.requireNonNull(location.getWorld(), "location world cannot be null");
        return blockKey(world.getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Nullable
    public Location toLocation() {
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new Location(world, x, y, z);
    }

    @NotNull
    public PlacedCore withLocation(@NotNull String newWorld, int newX, int newY, int newZ) {
        return new PlacedCore(
                id, territoryId, territoryName, providerName, ownerUuid, ownerName,
                tierId, newWorld, newX, newY, newZ, hologramEnabled, paidCurrency, paidAmount, createdAt
        );
    }

    @NotNull
    public PlacedCore withTierAndPayment(@NotNull String newTierId, @NotNull String newCurrency, double newPaidAmount) {
        return new PlacedCore(
                id, territoryId, territoryName, providerName, ownerUuid, ownerName,
                newTierId, worldName, x, y, z, hologramEnabled, newCurrency, newPaidAmount, createdAt
        );
    }

    @NotNull
    public PlacedCore withHologramEnabled(boolean enabled) {
        return new PlacedCore(
                id, territoryId, territoryName, providerName, ownerUuid, ownerName,
                tierId, worldName, x, y, z, enabled, paidCurrency, paidAmount, createdAt
        );
    }

    @NotNull
    public PlacedCore withTerritoryIdentity(@NotNull String newTerritoryId, @NotNull String newTerritoryName) {
        return new PlacedCore(
                id, newTerritoryId, newTerritoryName, providerName, ownerUuid, ownerName,
                tierId, worldName, x, y, z, hologramEnabled, paidCurrency, paidAmount, createdAt
        );
    }
}
