package dev.territorialcore.config;

import org.bukkit.Material;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 领地核心方块与物品外观定义：支持原版方块、CustomModelData、头颅 Base64、ItemsAdder、CraftEngine。
 */
public record CoreVisualSpec(
        @NotNull Material fallbackMaterial,
        int customModelData,
        @Nullable String skullBase64,
        @Nullable String itemsAdderId,
        @Nullable String craftEngineId,
        @NotNull String displayName,
        @NotNull List<String> lore,
        boolean glow
) {
    public boolean hasItemsAdder() {
        return itemsAdderId != null && !itemsAdderId.isBlank();
    }

    public boolean hasCraftEngine() {
        return craftEngineId != null && !craftEngineId.isBlank();
    }

    public boolean hasSkullTexture() {
        return skullBase64 != null && !skullBase64.isBlank();
    }
}
