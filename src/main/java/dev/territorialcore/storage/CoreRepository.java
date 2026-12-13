package dev.territorialcore.storage;

import dev.territorialcore.model.PlacedCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 领地核心数据仓库抽象接口（当前实现 SQLite，预留 MySQL 扩展）。
 */
public interface CoreRepository {

    void init() throws Exception;

    void close();

    @NotNull
    Optional<PlacedCore> findById(@NotNull UUID id);

    @NotNull
    Optional<PlacedCore> findByLocation(@NotNull String worldName, int x, int y, int z);

    @NotNull
    Optional<PlacedCore> findByTerritoryName(@NotNull String territoryName);

    @NotNull
    Optional<PlacedCore> findByTerritoryId(@NotNull String territoryId);

    @NotNull
    List<PlacedCore> findByOwner(@NotNull UUID ownerUuid);

    @NotNull
    Collection<PlacedCore> findAll();

    int countByOwner(@NotNull UUID ownerUuid);

    @NotNull
    CompletableFuture<Void> save(@NotNull PlacedCore core);

    @NotNull
    CompletableFuture<Void> delete(@NotNull UUID coreId);

    @Nullable
    PlacedCore updateCacheOnly(@NotNull PlacedCore core);
}
