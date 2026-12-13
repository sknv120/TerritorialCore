package dev.territorialcore.config;

import dev.territorialcore.model.BoundingBox3D;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * 禁放区域配置（支持 "x1,y1,z1;x2,y2,z2" 格式解析）。
 */
public record DisableRegion(@NotNull String worldName, @NotNull BoundingBox3D box) {

    @Nullable
    public static DisableRegion parse(@NotNull String worldName, @NotNull String expr) {
        String[] parts = expr.split(";");
        if (parts.length != 2) {
            return null;
        }
        String[] p1 = parts[0].trim().split(",");
        String[] p2 = parts[1].trim().split(",");
        if (p1.length != 3 || p2.length != 3) {
            return null;
        }
        try {
            int x1 = Integer.parseInt(p1[0].trim());
            int y1 = Integer.parseInt(p1[1].trim());
            int z1 = Integer.parseInt(p1[2].trim());
            int x2 = Integer.parseInt(p2[0].trim());
            int y2 = Integer.parseInt(p2[1].trim());
            int z2 = Integer.parseInt(p2[2].trim());
            return new DisableRegion(worldName, new BoundingBox3D(worldName, x1, y1, z1, x2, y2, z2));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
