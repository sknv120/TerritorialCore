package dev.territorialcore.territory;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * 领地创建、扩容或删除操作的统一返回结果。
 */
public record TerritoryOperationResult(
        boolean success,
        @Nullable TerritoryInfo territory,
        @Nullable String errorMessage
) {
    @NotNull
    public static TerritoryOperationResult ok(@Nullable TerritoryInfo territory) {
        return new TerritoryOperationResult(true, territory, null);
    }

    @NotNull
    public static TerritoryOperationResult fail(@NotNull String errorMessage) {
        return new TerritoryOperationResult(false, null, errorMessage);
    }
}
