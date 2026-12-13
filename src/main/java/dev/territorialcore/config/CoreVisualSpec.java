package dev.territorialcore.config;

import org.bukkit.Material;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 领地核心方块与物品外观定义：
 * 优先支持 Paper 1.21 原生 item_model + ItemDisplay 3D 自定义方块覆盖、CraftEngine、ItemsAdder、
 * CustomModelData 与自定义头颅 Base64，尽量彻底替代原版方块外观。
 */
public record CoreVisualSpec(
        @NotNull Material fallbackMaterial,
        int customModelData,
        @Nullable String itemModel,
        boolean displayOverlayEnabled,
        @NotNull Material overlayBaseMaterial,
        @Nullable String skullBase64,
        @Nullable String itemsAdderId,
        @Nullable String craftEngineId,
        @NotNull String displayName,
        @NotNull List<String> lore,
        boolean glow
) {
    public boolean hasItemModel() {
        return itemModel != null && !itemModel.isBlank();
    }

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
