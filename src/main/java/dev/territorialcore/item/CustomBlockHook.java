package dev.territorialcore.item;

import dev.lone.itemsadder.api.CustomBlock;
import dev.lone.itemsadder.api.CustomStack;
import dev.territorialcore.config.CoreVisualSpec;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.bukkit.item.BukkitItemDefinition;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Logger;

/**
 * ItemsAdder 与 CraftEngine 软依赖隔离钩子。
 * 所有第三方类引用均延迟隔离在内部静态类中，未安装对应插件时绝不会触发 NoClassDefFoundError。
 */
public final class CustomBlockHook {

    private final Logger logger;

    public CustomBlockHook(@NotNull Logger logger) {
        this.logger = logger;
    }

    public boolean isItemsAdderEnabled() {
        return Bukkit.getPluginManager().isPluginEnabled("ItemsAdder");
    }

    public boolean isCraftEngineEnabled() {
        return Bukkit.getPluginManager().isPluginEnabled("CraftEngine");
    }

    /**
     * 尝试通过 CraftEngine 或 ItemsAdder 构建基础自定义物品堆，未配置或未启用时返回 null。
     */
    @Nullable
    public ItemStack createCustomItemBase(@NotNull CoreVisualSpec spec) {
        if (spec.hasCraftEngine() && isCraftEngineEnabled()) {
            try {
                ItemStack ce = CraftEngineBridge.createItem(spec.craftEngineId());
                if (ce != null) return ce;
            } catch (Throwable t) {
                logger.warning("构建 CraftEngine 自定义物品失败 (" + spec.craftEngineId() + "): " + t.getMessage());
            }
        }
        if (spec.hasItemsAdder() && isItemsAdderEnabled()) {
            try {
                ItemStack ia = ItemsAdderBridge.createItem(spec.itemsAdderId());
                if (ia != null) return ia;
            } catch (Throwable t) {
                logger.warning("构建 ItemsAdder 自定义物品失败 (" + spec.itemsAdderId() + "): " + t.getMessage());
            }
        }
        return null;
    }

    /**
     * 在世界指定位置放置核心外观方块（用于核心移动、原位升阶替换外观）。
     */
    public void placeCoreBlock(@NotNull Location location, @NotNull CoreVisualSpec spec) {
        if (spec.hasCraftEngine() && isCraftEngineEnabled()) {
            try {
                if (CraftEngineBridge.placeBlock(location, spec.craftEngineId())) {
                    return;
                }
            } catch (Throwable t) {
                logger.warning("放置 CraftEngine 自定义方块失败 (" + spec.craftEngineId() + "): " + t.getMessage());
            }
        }
        if (spec.hasItemsAdder() && isItemsAdderEnabled()) {
            try {
                if (ItemsAdderBridge.placeBlock(location, spec.itemsAdderId())) {
                    return;
                }
            } catch (Throwable t) {
                logger.warning("放置 ItemsAdder 自定义方块失败 (" + spec.itemsAdderId() + "): " + t.getMessage());
            }
        }
        Block block = location.getBlock();
        if (spec.displayOverlayEnabled()) {
            block.setType(spec.overlayBaseMaterial(), true);
        } else {
            block.setType(spec.fallbackMaterial(), true);
        }
    }

    /**
     * 安全移除领地核心位置的方块（优先使用 CraftEngine / ItemsAdder 原生移除，避免自定义方块数据残留）。
     */
    public void removeCoreBlock(@NotNull Location location, @Nullable Player actor) {
        Block block = location.getBlock();
        if (isCraftEngineEnabled()) {
            try {
                if (CraftEngineBridge.removeBlockIfCustom(block, actor)) {
                    return;
                }
            } catch (Throwable t) {
                logger.warning("移除 CraftEngine 方块异常: " + t.getMessage());
            }
        }
        if (isItemsAdderEnabled()) {
            try {
                if (ItemsAdderBridge.removeBlockIfCustom(block)) {
                    return;
                }
            } catch (Throwable t) {
                logger.warning("移除 ItemsAdder 方块异常: " + t.getMessage());
            }
        }
        block.setType(Material.AIR, true);
    }

    private static final class CraftEngineBridge {
        @Nullable
        static ItemStack createItem(@NotNull String id) {
            BukkitItemDefinition def = CraftEngineItems.byId(id);
            return def != null ? def.buildBukkitItem() : null;
        }

        static boolean placeBlock(@NotNull Location location, @NotNull String id) {
            Key key = Key.of(id);
            return CraftEngineBlocks.place(location, key, true);
        }

        static boolean removeBlockIfCustom(@NotNull Block block, @Nullable Player actor) {
            if (!CraftEngineBlocks.isCustomBlock(block)) {
                return false;
            }
            return CraftEngineBlocks.remove(block, actor, false, false, true);
        }
    }

    private static final class ItemsAdderBridge {
        @Nullable
        static ItemStack createItem(@NotNull String id) {
            CustomStack stack = CustomStack.getInstance(id);
            return stack != null ? stack.getItemStack() : null;
        }

        static boolean placeBlock(@NotNull Location location, @NotNull String id) {
            CustomBlock block = CustomBlock.place(id, location);
            return block != null;
        }

        static boolean removeBlockIfCustom(@NotNull Block block) {
            CustomBlock custom = CustomBlock.byAlreadyPlaced(block);
            if (custom == null) {
                return false;
            }
            return CustomBlock.remove(block.getLocation());
        }
    }
}
