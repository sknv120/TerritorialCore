package dev.territorialcore;

import dev.territorialcore.config.DisableRegion;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.model.BoundingBox3D;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.storage.SqliteCoreRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class TerritorialCoreUnitTest {

    @Test
    void testBoundingBoxContainsAndIntersects() {
        BoundingBox3D a = new BoundingBox3D("world", 0, -64, 0, 15, 319, 15);
        BoundingBox3D b = new BoundingBox3D("world", 15, 0, 15, 30, 100, 30);
        BoundingBox3D c = new BoundingBox3D("world", 16, 0, 16, 31, 100, 31);
        BoundingBox3D otherWorld = new BoundingBox3D("world_nether", 0, 0, 0, 10, 10, 10);

        assertEquals(16, a.getLengthX());
        assertEquals(16, a.getLengthZ());
        assertTrue(a.contains("world", 0, 64, 0));
        assertTrue(a.contains("world", 15, 64, 15));
        assertFalse(a.contains("world", 16, 64, 15));

        assertTrue(a.intersects(b));
        assertFalse(a.intersects(c));
        assertFalse(a.intersects(otherWorld));
    }

    @Test
    void testDisableRegionParse() {
        DisableRegion region = DisableRegion.parse("world", "100,100,100;0,0,0");
        assertNotNull(region);
        assertEquals(0, region.box().getMinX());
        assertEquals(100, region.box().getMaxX());
        assertTrue(region.box().contains("world", 50, 50, 50));
        assertNull(DisableRegion.parse("world", "invalid-expr"));
    }

    @Test
    void testLegacyToMiniMessageConversion() {
        String raw = "&#38bdf8&l标题 &a成功 &r普通";
        String converted = MessageService.convertLegacyToMiniMessage(raw);
        assertEquals("<#38bdf8><bold>标题 <green>成功 <reset>普通", converted);
    }

    @Test
    void testExperienceMathConsistency() {
        assertEquals(0, EconomyService.getExpAtLevel(0));
        assertEquals(7, EconomyService.getExpToNextLevel(0));
        assertEquals(7, EconomyService.getExpAtLevel(1));
        assertEquals(315, EconomyService.getExpAtLevel(15));
        assertTrue(EconomyService.getExpAtLevel(30) > EconomyService.getExpAtLevel(15));
    }

    @Test
    void testSqliteRepositoryCrudAndReload(@TempDir Path tempDir) throws Exception {
        File dbFile = tempDir.resolve("cores.db").toFile();
        SqliteCoreRepository repo = new SqliteCoreRepository(dbFile, Logger.getLogger("test"));
        repo.init();

        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        PlacedCore core = new PlacedCore(
                id, "101", "Steve_tier1_1", "Dominion",
                owner, "Steve", "tier1", "world",
                10, 64, -20, true, "VAULT", 1000.0, System.currentTimeMillis()
        );

        repo.save(core).join();
        assertTrue(repo.findById(id).isPresent());
        assertTrue(repo.findByLocation("world", 10, 64, -20).isPresent());
        assertTrue(repo.findByTerritoryName("steve_tier1_1").isPresent());
        assertEquals(1, repo.countByOwner(owner));

        // 测试移动坐标后旧坐标索引自动清理
        PlacedCore moved = core.withLocation("world", 15, 65, -18);
        repo.save(moved).join();
        assertTrue(repo.findByLocation("world", 10, 64, -20).isEmpty());
        assertTrue(repo.findByLocation("world", 15, 65, -18).isPresent());

        repo.close();

        // 重新打开数据库校验持久化完整性
        SqliteCoreRepository reopened = new SqliteCoreRepository(dbFile, Logger.getLogger("test"));
        reopened.init();
        PlacedCore loaded = reopened.findById(id).orElseThrow();
        assertEquals(15, loaded.getX());
        assertEquals(65, loaded.getY());
        assertEquals(-18, loaded.getZ());
        assertEquals(1000.0, loaded.getPaidAmount(), 1e-6);

        reopened.delete(id).join();
        assertTrue(reopened.findById(id).isEmpty());
        assertEquals(0, reopened.countByOwner(owner));
        reopened.close();
    }
}
