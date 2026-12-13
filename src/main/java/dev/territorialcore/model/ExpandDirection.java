package dev.territorialcore.model;

import org.jetbrains.annotations.NotNull;

/**
 * 领地自定义扩展的六向方向枚举。
 */
public enum ExpandDirection {
    NORTH("北", "-Z"),
    SOUTH("南", "+Z"),
    EAST("东", "+X"),
    WEST("西", "-X"),
    UP("上", "+Y"),
    DOWN("下", "-Y");

    private final String chineseName;
    private final String axisLabel;

    ExpandDirection(String chineseName, String axisLabel) {
        this.chineseName = chineseName;
        this.axisLabel = axisLabel;
    }

    @NotNull
    public String getChineseName() {
        return chineseName;
    }

    @NotNull
    public String getAxisLabel() {
        return axisLabel;
    }

    @NotNull
    public String getDisplayLabel() {
        return chineseName + " (" + axisLabel + ")";
    }

    /**
     * 根据玩家视角 yaw / pitch 判定面向方向。
     *
     * @param yaw             玩家水平偏航角
     * @param pitch           玩家垂直俯仰角（-90 抬头看天，+90 低头看地）
     * @param allowVertical   是否允许上下延伸（当领地已无视 Y 轴覆盖全高度时为 false）
     */
    @NotNull
    public static ExpandDirection fromLook(float yaw, float pitch, boolean allowVertical) {
        if (allowVertical) {
            if (pitch <= -45.0f) {
                return UP;
            }
            if (pitch >= 45.0f) {
                return DOWN;
            }
        }
        float norm = yaw % 360.0f;
        if (norm < 0.0f) {
            norm += 360.0f;
        }
        // Minecraft Yaw: 0=South(+Z), 90=West(-X), 180=North(-Z), 270=East(+X)
        if (norm >= 315.0f || norm < 45.0f) {
            return SOUTH;
        }
        if (norm < 135.0f) {
            return WEST;
        }
        if (norm < 225.0f) {
            return NORTH;
        }
        return EAST;
    }
}
