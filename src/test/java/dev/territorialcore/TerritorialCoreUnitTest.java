package dev.territorialcore;

import dev.territorialcore.config.DisableRegion;
import dev.territorialcore.config.ExpandFormulaMode;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.model.BoundingBox3D;
import dev.territorialcore.model.ExpandDirection;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.service.CoreService;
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

        // 测试改名后领地名索引自动同步
        PlacedCore renamed = moved.withTerritoryIdentity("NewHome", "NewHome");
        repo.save(renamed).join();
        assertTrue(repo.findByTerritoryName("steve_tier1_1").isEmpty());
        assertTrue(repo.findByTerritoryName("NewHome").isPresent());

        repo.close();

        // 重新打开数据库校验持久化完整性
        SqliteCoreRepository reopened = new SqliteCoreRepository(dbFile, Logger.getLogger("test"));
        reopened.init();
        PlacedCore loaded = reopened.findById(id).orElseThrow();
        assertEquals(15, loaded.getX());
        assertEquals(65, loaded.getY());
        assertEquals(-18, loaded.getZ());
        assertEquals("NewHome", loaded.getTerritoryName());
        assertEquals(1000.0, loaded.getPaidAmount(), 1e-6);

        reopened.delete(id).join();
        assertTrue(reopened.findById(id).isEmpty());
        assertEquals(0, reopened.countByOwner(owner));
        reopened.close();
    }

    @Test
    void testExpandDirectionAndBoundingBoxExtend() {
        // Minecraft yaw: 0=South, 90=West, 180=North, 270=East
        assertEquals(ExpandDirection.SOUTH, ExpandDirection.fromLook(0f, 0f, true));
        assertEquals(ExpandDirection.WEST, ExpandDirection.fromLook(90f, 0f, true));
        assertEquals(ExpandDirection.NORTH, ExpandDirection.fromLook(180f, 0f, true));
        assertEquals(ExpandDirection.EAST, ExpandDirection.fromLook(270f, 0f, true));
        assertEquals(ExpandDirection.UP, ExpandDirection.fromLook(0f, -60f, true));
        assertEquals(ExpandDirection.DOWN, ExpandDirection.fromLook(0f, 60f, true));
        // ignoreY=true (allowVertical=false) 时低头看地也应回退到水平方向
        assertEquals(ExpandDirection.SOUTH, ExpandDirection.fromLook(0f, 75f, false));

        BoundingBox3D box = new BoundingBox3D("world", 0, 0, 0, 15, 63, 15);
        BoundingBox3D eastExpanded = box.expand(ExpandDirection.EAST, 5, -64, 319);
        assertEquals(21, eastExpanded.getLengthX());
        assertEquals(16, eastExpanded.getLengthZ());

        BoundingBox3D upClamped = box.expand(ExpandDirection.UP, 500, -64, 319);
        assertEquals(319, upClamped.getMaxY());

        BoundingBox3D union = eastExpanded.union(new BoundingBox3D("world", -8, -64, -8, 15, 319, 15));
        assertEquals(-8, union.getMinX());
        assertEquals(20, union.getMaxX());
    }

    @Test
    void testCustomExpandCostMultiplierProduct() {
        BoundingBox3D box = new BoundingBox3D("world", 0, -64, 0, 15, 319, 15); // 16x16
        // PER_AREA: 5 blocks * 16 perpendicular span * 10 base * 1.2 global * 1.5 tier = 1440
        double areaCost = CoreService.calculateExpandCost(
                ExpandFormulaMode.PER_AREA, box, ExpandDirection.EAST, 5, 10.0, 1.2, 1.5
        );
        assertEquals(1440.0, areaCost, 1e-6);

        // PER_BLOCK: 5 blocks * 100 base * 1.2 global * 1.5 tier = 900
        double linearCost = CoreService.calculateExpandCost(
                ExpandFormulaMode.PER_BLOCK, box, ExpandDirection.NORTH, 5, 100.0, 1.2, 1.5
        );
        assertEquals(900.0, linearCost, 1e-6);
    }
}
