package dev.territorialcore.config;

import org.jetbrains.annotations.NotNull;

import java.util.Locale;

/**
 * 自定义方向扩展的计费公式模式。
 */
public enum ExpandFormulaMode {
    /** 新增平面面积模式：延伸格数 × 垂直边长 × 单价 × 全局倍率 × 阶位倍率 */
    PER_AREA,
    /** 按延伸格数线性模式：延伸格数 × 单价 × 全局倍率 × 阶位倍率 */
    PER_BLOCK;

    @NotNull
    public static ExpandFormulaMode fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return PER_AREA;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT).replace('-', '_')) {
            case "PER_BLOCK", "BLOCK", "LINEAR" -> PER_BLOCK;
            default -> PER_AREA;
        };
    }
}
