package dev.territorialcore.model;

import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * 不可变三维坐标盒，用于领地范围计算、重叠检测与粒子预览边界采样。
 */
public final class BoundingBox3D {

    private final String worldName;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    public BoundingBox3D(@NotNull String worldName, int x1, int y1, int z1, int x2, int y2, int z2) {
        this.worldName = Objects.requireNonNull(worldName, "worldName");
        this.minX = Math.min(x1, x2);
        this.minY = Math.min(y1, y2);
        this.minZ = Math.min(z1, z2);
        this.maxX = Math.max(x1, x2);
        this.maxY = Math.max(y1, y2);
        this.maxZ = Math.max(z1, z2);
    }

    /**
     * 以核心方块为中心生成范围盒。
     *
     * @param center   中心方块位置
     * @param sizeX    X 方向总边长（例如 16 表示共 16 格宽）
     * @param sizeY    Y 方向总高度（ignoreY 为 true 时忽略）
     * @param sizeZ    Z 方向总边长
     * @param ignoreY  是否无视 Y 轴（全世界高度圈地）
     */
    @NotNull
    public static BoundingBox3D aroundCenter(@NotNull Location center, int sizeX, int sizeY, int sizeZ, boolean ignoreY) {
        World world = Objects.requireNonNull(center.getWorld(), "center world cannot be null");
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();

        int halfXNeg = (Math.max(1, sizeX) - 1) / 2;
        int halfXPos = Math.max(1, sizeX) - 1 - halfXNeg;

        int halfZNeg = (Math.max(1, sizeZ) - 1) / 2;
        int halfZPos = Math.max(1, sizeZ) - 1 - halfZNeg;

        int yMin;
        int yMax;
        if (ignoreY) {
            yMin = world.getMinHeight();
            yMax = world.getMaxHeight() - 1;
        } else {
            int halfYNeg = (Math.max(1, sizeY) - 1) / 2;
            int halfYPos = Math.max(1, sizeY) - 1 - halfYNeg;
            yMin = Math.max(world.getMinHeight(), cy - halfYNeg);
            yMax = Math.min(world.getMaxHeight() - 1, cy + halfYPos);
        }

        return new BoundingBox3D(
                world.getName(),
                cx - halfXNeg, yMin, cz - halfZNeg,
                cx + halfXPos, yMax, cz + halfZPos
        );
    }

    public String getWorldName() {
        return worldName;
    }

    public int getMinX() {
        return minX;
    }

    public int getMinY() {
        return minY;
    }

    public int getMinZ() {
        return minZ;
    }

    public int getMaxX() {
        return maxX;
    }

    public int getMaxY() {
        return maxY;
    }

    public int getMaxZ() {
        return maxZ;
    }

    public int getLengthX() {
        return maxX - minX + 1;
    }

    public int getHeightY() {
        return maxY - minY + 1;
    }

    public int getLengthZ() {
        return maxZ - minZ + 1;
    }

    public long getVolume() {
        return (long) getLengthX() * getHeightY() * getLengthZ();
    }

    public boolean contains(@NotNull String world, int x, int y, int z) {
        return worldName.equalsIgnoreCase(world)
                && x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }

    public boolean contains(@NotNull Location loc) {
        return loc.getWorld() != null && contains(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    public boolean intersects(@NotNull BoundingBox3D other) {
        if (!this.worldName.equalsIgnoreCase(other.worldName)) {
            return false;
        }
        return this.minX <= other.maxX && this.maxX >= other.minX
                && this.minY <= other.maxY && this.maxY >= other.minY
                && this.minZ <= other.maxZ && this.maxZ >= other.minZ;
    }

    @NotNull
    public Location getMinLocation(@NotNull World world) {
        return new Location(world, minX, minY, minZ);
    }

    @NotNull
    public Location getMaxLocation(@NotNull World world) {
        return new Location(world, maxX, maxY, maxZ);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BoundingBox3D that)) return false;
        return minX == that.minX && minY == that.minY && minZ == that.minZ
                && maxX == that.maxX && maxY == that.maxY && maxZ == that.maxZ
                && worldName.equalsIgnoreCase(that.worldName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(worldName.toLowerCase(), minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public String toString() {
        return worldName + "[" + minX + "," + minY + "," + minZ + " -> " + maxX + "," + maxY + "," + maxZ + "]";
    }
}
