package dev.territorialcore.hologram;

import dev.territorialcore.config.CoreTier;
import dev.territorialcore.model.PlacedCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 领地核心悬浮全息统一抽象接口。
 */
public interface HologramProvider {

    @NotNull
    String getName();

    void spawnOrUpdate(@NotNull PlacedCore core, @Nullable CoreTier tier);

    void remove(@NotNull PlacedCore core);

    void removeById(@NotNull UUID coreId);

    void removeAll();
}
