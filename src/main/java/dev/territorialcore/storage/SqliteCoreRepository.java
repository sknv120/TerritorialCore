package dev.territorialcore.storage;

import dev.territorialcore.model.PlacedCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * SQLite 持久化仓库：
 * - 单线程串行写队列避免 SQLITE_BUSY 锁冲突，天然适配 Folia 多区域并发事件
 * - 启动全量加载至并发内存索引，游戏事件查询 O(1) 零阻塞
 */
public final class SqliteCoreRepository implements CoreRepository {

    private final File dbFile;
    private final Logger logger;
    private final ExecutorService dbExecutor;

    private final Map<UUID, PlacedCore> byId = new ConcurrentHashMap<>();
    private final Map<String, UUID> byBlockKey = new ConcurrentHashMap<>();
    private final Map<String, UUID> byTerritoryName = new ConcurrentHashMap<>();
    private final Map<String, UUID> byTerritoryId = new ConcurrentHashMap<>();

    private Connection connection;

    public SqliteCoreRepository(@NotNull File dbFile, @NotNull Logger logger) {
        this.dbFile = dbFile;
        this.logger = logger;
        this.dbExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "TerritorialCore-SQLite-Worker");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void init() throws Exception {
        File parent = dbFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        Class.forName("org.sqlite.JDBC");
        this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL;");
            stmt.execute("PRAGMA synchronous=NORMAL;");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS territorial_cores (
                        id TEXT PRIMARY KEY,
                        territory_id TEXT NOT NULL,
                        territory_name TEXT NOT NULL,
                        provider_name TEXT NOT NULL,
                        owner_uuid TEXT NOT NULL,
                        owner_name TEXT NOT NULL,
                        tier_id TEXT NOT NULL,
                        world_name TEXT NOT NULL,
                        x INTEGER NOT NULL,
                        y INTEGER NOT NULL,
                        z INTEGER NOT NULL,
                        hologram_enabled INTEGER NOT NULL DEFAULT 1,
                        paid_currency TEXT NOT NULL DEFAULT 'FREE',
                        paid_amount REAL NOT NULL DEFAULT 0.0,
                        created_at INTEGER NOT NULL
                    );
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_tc_owner ON territorial_cores(owner_uuid);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_tc_loc ON territorial_cores(world_name, x, y, z);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_tc_tname ON territorial_cores(territory_name);");
        }

        loadAllIntoCache();
    }

    private void loadAllIntoCache() throws SQLException {
        byId.clear();
        byBlockKey.clear();
        byTerritoryName.clear();
        byTerritoryId.clear();

        String sql = "SELECT * FROM territorial_cores";
        try (Statement stmt = connection.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                PlacedCore core = new PlacedCore(
                        UUID.fromString(rs.getString("id")),
                        rs.getString("territory_id"),
                        rs.getString("territory_name"),
                        rs.getString("provider_name"),
                        UUID.fromString(rs.getString("owner_uuid")),
                        rs.getString("owner_name"),
                        rs.getString("tier_id"),
                        rs.getString("world_name"),
                        rs.getInt("x"),
                        rs.getInt("y"),
                        rs.getInt("z"),
                        rs.getInt("hologram_enabled") != 0,
                        rs.getString("paid_currency"),
                        rs.getDouble("paid_amount"),
                        rs.getLong("created_at")
                );
                indexCore(core);
            }
        }
    }

    private synchronized void indexCore(@NotNull PlacedCore core) {
        PlacedCore old = byId.put(core.getId(), core);
        if (old != null) {
            byBlockKey.remove(old.getBlockKey());
            byTerritoryName.remove(old.getTerritoryName().toLowerCase(Locale.ROOT));
            byTerritoryId.remove(old.getTerritoryId().toLowerCase(Locale.ROOT));
        }
        byBlockKey.put(core.getBlockKey(), core.getId());
        byTerritoryName.put(core.getTerritoryName().toLowerCase(Locale.ROOT), core.getId());
        byTerritoryId.put(core.getTerritoryId().toLowerCase(Locale.ROOT), core.getId());
    }

    private synchronized void unindexCore(@NotNull UUID id) {
        PlacedCore old = byId.remove(id);
        if (old != null) {
            byBlockKey.remove(old.getBlockKey());
            byTerritoryName.remove(old.getTerritoryName().toLowerCase(Locale.ROOT));
            byTerritoryId.remove(old.getTerritoryId().toLowerCase(Locale.ROOT));
        }
    }

    @Override
    public void close() {
        dbExecutor.shutdown();
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "关闭 SQLite 连接时出错", e);
        }
    }

    @Override
    @NotNull
    public Optional<PlacedCore> findById(@NotNull UUID id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    @NotNull
    public Optional<PlacedCore> findByLocation(@NotNull String worldName, int x, int y, int z) {
        UUID id = byBlockKey.get(PlacedCore.blockKey(worldName, x, y, z));
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    @Override
    @NotNull
    public Optional<PlacedCore> findByTerritoryName(@NotNull String territoryName) {
        UUID id = byTerritoryName.get(territoryName.toLowerCase(Locale.ROOT));
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    @Override
    @NotNull
    public Optional<PlacedCore> findByTerritoryId(@NotNull String territoryId) {
        UUID id = byTerritoryId.get(territoryId.toLowerCase(Locale.ROOT));
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    @Override
    @NotNull
    public List<PlacedCore> findByOwner(@NotNull UUID ownerUuid) {
        List<PlacedCore> result = new ArrayList<>();
        for (PlacedCore core : byId.values()) {
            if (core.getOwnerUuid().equals(ownerUuid)) {
                result.add(core);
            }
        }
        return result;
    }

    @Override
    @NotNull
    public Collection<PlacedCore> findAll() {
        return Collections.unmodifiableCollection(byId.values());
    }

    @Override
    public int countByOwner(@NotNull UUID ownerUuid) {
        int count = 0;
        for (PlacedCore core : byId.values()) {
            if (core.getOwnerUuid().equals(ownerUuid)) {
                count++;
            }
        }
        return count;
    }

    @Override
    @NotNull
    public CompletableFuture<Void> save(@NotNull PlacedCore core) {
        indexCore(core);
        return CompletableFuture.runAsync(() -> upsertBlocking(core), dbExecutor);
    }

    private void upsertBlocking(@NotNull PlacedCore core) {
        String sql = """
                INSERT INTO territorial_cores (
                    id, territory_id, territory_name, provider_name, owner_uuid, owner_name,
                    tier_id, world_name, x, y, z, hologram_enabled, paid_currency, paid_amount, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    territory_id = excluded.territory_id,
                    territory_name = excluded.territory_name,
                    provider_name = excluded.provider_name,
                    owner_uuid = excluded.owner_uuid,
                    owner_name = excluded.owner_name,
                    tier_id = excluded.tier_id,
                    world_name = excluded.world_name,
                    x = excluded.x,
                    y = excluded.y,
                    z = excluded.z,
                    hologram_enabled = excluded.hologram_enabled,
                    paid_currency = excluded.paid_currency,
                    paid_amount = excluded.paid_amount
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, core.getId().toString());
            ps.setString(2, core.getTerritoryId());
            ps.setString(3, core.getTerritoryName());
            ps.setString(4, core.getProviderName());
            ps.setString(5, core.getOwnerUuid().toString());
            ps.setString(6, core.getOwnerName());
            ps.setString(7, core.getTierId());
            ps.setString(8, core.getWorldName());
            ps.setInt(9, core.getX());
            ps.setInt(10, core.getY());
            ps.setInt(11, core.getZ());
            ps.setInt(12, core.isHologramEnabled() ? 1 : 0);
            ps.setString(13, core.getPaidCurrency());
            ps.setDouble(14, core.getPaidAmount());
            ps.setLong(15, core.getCreatedAt());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "保存领地核心数据失败: " + core.getId(), e);
        }
    }

    @Override
    @NotNull
    public CompletableFuture<Void> delete(@NotNull UUID coreId) {
        unindexCore(coreId);
        return CompletableFuture.runAsync(() -> {
            try (PreparedStatement ps = connection.prepareStatement("DELETE FROM territorial_cores WHERE id = ?")) {
                ps.setString(1, coreId.toString());
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.log(Level.SEVERE, "删除领地核心数据失败: " + coreId, e);
            }
        }, dbExecutor);
    }

    @Override
    @Nullable
    public PlacedCore updateCacheOnly(@NotNull PlacedCore core) {
        PlacedCore previous = byId.get(core.getId());
        indexCore(core);
        return previous;
    }
}
