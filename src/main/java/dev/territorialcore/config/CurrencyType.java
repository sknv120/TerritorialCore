package dev.territorialcore.config;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 支持的领地核心商店支付与退款货币类型。
 */
public enum CurrencyType {
    VAULT("金币"),
    PLAYER_POINTS("点券"),
    EXP_POINTS("经验值"),
    EXP_LEVEL("经验等级"),
    FREE("免费");

    private final String defaultDisplayName;

    CurrencyType(String defaultDisplayName) {
        this.defaultDisplayName = defaultDisplayName;
    }

    public String getDefaultDisplayName() {
        return defaultDisplayName;
    }

    @NotNull
    public static CurrencyType fromString(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return VAULT;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT).replace('-', '_')) {
            case "VAULT", "MONEY", "GOLD", "COIN", "ECO" -> VAULT;
            case "PLAYER_POINTS", "POINTS", "POINT", "PP" -> PLAYER_POINTS;
            case "EXP_POINTS", "EXP", "XP" -> EXP_POINTS;
            case "EXP_LEVEL", "LEVEL", "LVL", "XP_LEVEL" -> EXP_LEVEL;
            case "FREE", "NONE" -> FREE;
            default -> VAULT;
        };
    }
}
