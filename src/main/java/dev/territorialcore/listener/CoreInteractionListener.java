package dev.territorialcore.listener;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.gui.GuiManager;
import dev.territorialcore.hologram.HologramManager;
import dev.territorialcore.item.CoreDisplayManager;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.service.CoreService;
import dev.territorialcore.storage.CoreRepository;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 领地核心交互与保护事件监听器：
 * 放置建地、补充核心、移动确认、右键管理 GUI、左键破坏确认/回收、防爆炸/活塞、区块加载重建全息。
 */
public final class CoreInteractionListener implements Listener {

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final CoreRepository repository;
    private final CoreItemService itemService;
    private final CoreDisplayManager displayManager;
    private final CoreService coreService;
    private final HologramManager hologramManager;
    private final GuiManager guiManager;
    private final PlatformScheduler scheduler;
    private final Logger logger;

    public CoreInteractionListener(
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull CoreRepository repository,
            @NotNull CoreItemService itemService,
            @NotNull CoreDisplayManager displayManager,
            @NotNull CoreService coreService,
            @NotNull HologramManager hologramManager,
            @NotNull GuiManager guiManager,
            @NotNull PlatformScheduler scheduler,
            @NotNull Logger logger
    ) {
        this.configManager = configManager;
        this.messageService = messageService;
        this.repository = repository;
        this.itemService = itemService;
        this.displayManager = displayManager;
        this.coreService = coreService;
        this.hologramManager = hologramManager;
        this.guiManager = guiManager;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(@NotNull BlockPlaceEvent event) {
        Player player = event.getPlayer();
        ItemStack item = event.getItemInHand();

        if (!itemService.isAnyCoreItem(item)) {
            return;
        }

        if (coreService.isInMoveMode(player.getUniqueId())) {
            event.setCancelled(true);
            coreService.completeMoveTo(player, event.getBlockPlaced().getLocation());
            return;
        }

        boolean allowed;
        if (itemService.isSupplementCoreItem(item)) {
            allowed = coreService.handleSupplementCorePlace(player, event.getBlockPlaced());
        } else {
            allowed = coreService.handleTierCorePlace(player, event.getBlockPlaced(), item);
        }

        if (!allowed) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(@NotNull BlockBreakEvent event) {
        Block block = event.getBlock();
        Optional<PlacedCore> opt = repository.findByLocation(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ()
        );
        if (opt.isEmpty()) {
            return;
        }
        // 永远取消原版破坏，防止原版掉落复制核心；由 CoreService 统一处理确认、删除领地与返还
        event.setCancelled(true);
        coreService.handleCoreBreakAttempt(event.getPlayer(), opt.get());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(@NotNull PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();

        // 移动模式下，右键目标方块表面即可将核心迁移至相邻空气位；潜行左键空气可取消移动模式
        if (coreService.isInMoveMode(player.getUniqueId())) {
            if (event.getAction() == Action.LEFT_CLICK_AIR && player.isSneaking()) {
                event.setCancelled(true);
                coreService.cancelMoveMode(player);
                return;
            }
            if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
                event.setCancelled(true);
                Location target = event.getClickedBlock().getRelative(event.getBlockFace()).getLocation();
                coreService.completeMoveTo(player, target);
                return;
            }
        }

        // 生存模式下敲击隐形碰撞底座 (BARRIER) 不会触发 BlockBreakEvent，在此接管左键破坏确认/回收流程
        if (event.getAction() == Action.LEFT_CLICK_BLOCK && event.getClickedBlock() != null) {
            Block clicked = event.getClickedBlock();
            if (clicked.getType() == Material.BARRIER && player.getGameMode() != GameMode.CREATIVE) {
                Optional<PlacedCore> opt = repository.findByLocation(
                        clicked.getWorld().getName(), clicked.getX(), clicked.getY(), clicked.getZ()
                );
                if (opt.isPresent()) {
                    event.setCancelled(true);
                    coreService.handleCoreBreakAttempt(player, opt.get());
                    return;
                }
            }
        }

        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }

        Block clicked = event.getClickedBlock();
        Optional<PlacedCore> opt = repository.findByLocation(
                clicked.getWorld().getName(), clicked.getX(), clicked.getY(), clicked.getZ()
        );
        if (opt.isEmpty()) {
            return;
        }

        event.setCancelled(true);
        PlacedCore core = opt.get();
        if (!coreService.canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        guiManager.openManageMenu(player, core);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(@NotNull EntityExplodeEvent event) {
        if (!configManager.isProtectFromExplosions()) return;
        event.blockList().removeIf(this::isPlacedCore);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(@NotNull BlockExplodeEvent event) {
        if (!configManager.isProtectFromExplosions()) return;
        event.blockList().removeIf(this::isPlacedCore);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(@NotNull BlockPistonExtendEvent event) {
        if (!configManager.isProtectFromPistons()) return;
        for (Block b : event.getBlocks()) {
            if (isPlacedCore(b)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(@NotNull BlockPistonRetractEvent event) {
        if (!configManager.isProtectFromPistons()) return;
        for (Block b : event.getBlocks()) {
            if (isPlacedCore(b)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAsyncChat(@NotNull AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (!coreService.isAwaitingExpandInput(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        String plain = PlainTextComponentSerializer.plainText().serialize(event.message());
        scheduler.runAtEntity(player, () -> coreService.handleExpandChatInput(player, plain));
    }

    @EventHandler
    public void onChunkLoad(@NotNull ChunkLoadEvent event) {
        Chunk chunk = event.getChunk();
        String worldName = chunk.getWorld().getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        for (PlacedCore core : repository.findAll()) {
            if (core.getWorldName().equalsIgnoreCase(worldName)
                    && (core.getX() >> 4) == cx
                    && (core.getZ() >> 4) == cz) {
                displayManager.refresh(core);
                if (core.isHologramEnabled()) {
                    hologramManager.refresh(core);
                }
            }
        }
    }

    @EventHandler
    public void onPlayerJoin(@NotNull PlayerJoinEvent event) {
        if (!configManager.isResourcePackAutoSendEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        // 延迟 40 tick (2秒) 下发，避免在 Velocity 切服/客户端加载世界瞬间发包被丢弃
        scheduler.runAtEntityLater(player, () -> sendResourcePackTo(player, false), 40L);
    }

    /**
     * 向指定玩家推送 TerritorialCore 自定义核心材质包（Adventure 多包叠加，不覆盖其他材质包）。
     */
    public void sendResourcePackTo(@NotNull Player player, boolean notifySender) {
        if (!player.isOnline()) return;
        String url = configManager.getResourcePackUrl();
        if (url.isBlank()) {
            if (notifySender) {
                messageService.sendRaw(player, "%prefix%&cconfig.yml 中未配置 resource-pack.url 直链！", Map.of());
            }
            return;
        }
        try {
            UUID packUuid = UUID.nameUUIDFromBytes(("territorialcore:" + url).getBytes(StandardCharsets.UTF_8));
            String sha1 = configManager.getResourcePackSha1();
            ResourcePackInfo packInfo = ResourcePackInfo.resourcePackInfo()
                    .id(packUuid)
                    .uri(URI.create(url))
                    .hash(sha1)
                    .build();
            ResourcePackRequest request = ResourcePackRequest.resourcePackRequest()
                    .packs(packInfo)
                    .prompt(messageService.parse(player, configManager.getResourcePackPrompt(), Map.of()))
                    .required(configManager.isResourcePackRequired())
                    .replace(false)
                    .build();
            player.sendResourcePacks(request);
            logger.info("已向玩家 " + player.getName() + " 下发领地核心材质包: " + url);
            if (notifySender) {
                messageService.sendRaw(player, "%prefix%&b已重新向你下发领地核心材质包，请在客户端弹窗中点击「是」加载！", Map.of());
            }
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "向玩家 " + player.getName() + " 下发材质包失败", ex);
            if (notifySender) {
                messageService.sendRaw(player, "%prefix%&c材质包下发失败: &f" + ex.getMessage(), Map.of());
            }
        }
    }

    @EventHandler
    public void onResourcePackStatus(@NotNull PlayerResourcePackStatusEvent event) {
        String url = configManager.getResourcePackUrl();
        if (url.isBlank()) return;
        UUID packUuid = UUID.nameUUIDFromBytes(("territorialcore:" + url).getBytes(StandardCharsets.UTF_8));
        if (!packUuid.equals(event.getID())) {
            return;
        }
        logger.info("玩家 " + event.getPlayer().getName() + " 领地核心材质包状态: " + event.getStatus());
        if (event.getStatus() == PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD
                || event.getStatus() == PlayerResourcePackStatusEvent.Status.FAILED_RELOAD
                || event.getStatus() == PlayerResourcePackStatusEvent.Status.INVALID_URL) {
            messageService.send(event.getPlayer(), "resource-pack-failed");
        } else if (event.getStatus() == PlayerResourcePackStatusEvent.Status.DECLINED) {
            messageService.sendRaw(event.getPlayer(),
                    "%prefix%&e你拒绝了领地核心材质包（或客户端服务器列表中禁用了服务器资源包），输入 &b/tcore pack &e可随时重新加载。",
                    Map.of());
        }
    }

    @EventHandler
    public void onPlayerQuit(@NotNull PlayerQuitEvent event) {
        coreService.clearPlayerSession(event.getPlayer().getUniqueId());
    }

    private boolean isPlacedCore(@NotNull Block block) {
        return repository.findByLocation(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ()
        ).isPresent();
    }
}
