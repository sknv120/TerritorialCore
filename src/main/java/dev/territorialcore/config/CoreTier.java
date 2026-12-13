package dev.territorialcore.config;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * 单阶领地核心的完整配置定义。
 */
public record CoreTier(
        @NotNull String id,
        @NotNull String displayName,
        int order,
        int sizeX,
        int sizeY,
        int sizeZ,
        boolean ignoreY,
        @NotNull CurrencyType currency,
        double price,
        boolean moneyBack,
        double refundRatio,
        boolean returnItemOnRecycle,
        @Nullable String nextTierId,
        @Nullable CurrencyType upgradeCurrency,
        double upgradePrice,
        double expandMultiplier,
        int shopSlot,
        boolean showInShop,
        @NotNull String placePermission,
        @NotNull CoreVisualSpec visual,
        @NotNull List<String> hologramLines,
        double hologramOffsetY,
        @NotNull Map<String, Boolean> defaultFlags,
        @NotNull List<String> successActions,
        @NotNull List<String> requiredBreakTools
) {
    public boolean canUpgrade() {
        return nextTierId != null && !nextTierId.isBlank();
    }

    @NotNull
    public CurrencyType effectiveUpgradeCurrency() {
        return upgradeCurrency != null ? upgradeCurrency : currency;
    }

    @NotNull
    public String formatSize() {
        if (ignoreY) {
            return sizeX + "x" + sizeZ + " (全高度)";
        }
        return sizeX + "x" + sizeY + "x" + sizeZ;
    }
}
