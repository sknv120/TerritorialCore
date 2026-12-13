package dev.territorialcore.resource;

import com.sun.net.httpserver.HttpServer;
import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.scheduler.PlatformScheduler;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 领地核心材质包管理器：
 * 1. 支持将内置 TerritorialCore-ResourcePack.zip 释放至数据目录并可选开启零依赖内置 HTTP 自托管 (self-host)
 * 2. 支持主直链 + 多条备用直链 (fallback-urls)，遇到 FAILED_DOWNLOAD 自动故障转移尝试下一条
 * 3. 追踪已成功加载资源包的玩家，支撑 AUTO 零黑紫自动降级与加载后自动刷新展示
 */
public final class ResourcePackManager {

    private record ActiveAttempt(UUID packUuid, int mirrorIndex, List<String> mirrors, String sha1) {
    }

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final MessageService messageService;
    private final PlatformScheduler scheduler;
    private final Logger logger;

    private final Set<UUID> loadedPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ActiveAttempt> pendingAttempts = new ConcurrentHashMap<>();

    private HttpServer selfHostServer;
    private byte[] bundledPackBytes;
    private String bundledPackSha1 = "";
    private Runnable onFirstPackLoadedCallback;

    public ResourcePackManager(
            @NotNull Plugin plugin,
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull PlatformScheduler scheduler
    ) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.messageService = messageService;
        this.scheduler = scheduler;
        this.logger = plugin.getLogger();
    }

    public void setOnFirstPackLoadedCallback(@Nullable Runnable callback) {
        this.onFirstPackLoadedCallback = callback;
    }

    public void startOrReload() {
        stopSelfHost();
        ensureLocalPackFile();
        if (configManager.isResourcePackSelfHostEnabled()) {
            startSelfHost();
        }
    }

    public void shutdown() {
        stopSelfHost();
        loadedPlayers.clear();
        pendingAttempts.clear();
    }

    private void ensureLocalPackFile() {
        File packFile = new File(plugin.getDataFolder(), "TerritorialCore-ResourcePack.zip");
        if (!packFile.exists()) {
            try {
                plugin.saveResource("TerritorialCore-ResourcePack.zip", false);
            } catch (Throwable ignored) {
            }
        }
        if (packFile.exists()) {
            try {
                this.bundledPackBytes = Files.readAllBytes(packFile.toPath());
                MessageDigest md = MessageDigest.getInstance("SHA-1");
                this.bundledPackSha1 = HexFormat.of().formatHex(md.digest(bundledPackBytes));
            } catch (Exception e) {
                logger.log(Level.WARNING, "读取本地 TerritorialCore-ResourcePack.zip 失败", e);
            }
        }
    }

    private void startSelfHost() {
        if (bundledPackBytes == null || bundledPackBytes.length == 0) {
            logger.warning("未找到本地 TerritorialCore-ResourcePack.zip，无法启动内置自托管 HTTP 服务。");
            return;
        }
        String bindHost = configManager.getResourcePackSelfHostBindHost();
        int bindPort = configManager.getResourcePackSelfHostBindPort();
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(bindHost, bindPort), 0);
            server.createContext("/pack.zip", exchange -> {
                byte[] data = this.bundledPackBytes;
                exchange.getResponseHeaders().set("Content-Type", "application/zip");
                exchange.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
                exchange.sendResponseHeaders(200, data.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(data);
                }
            });
            server.setExecutor(Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "TerritorialCore-PackHTTP");
                t.setDaemon(true);
                return t;
            }));
            server.start();
            this.selfHostServer = server;
            logger.info("已启动内置材质包自托管 HTTP 服务: http://" + bindHost + ":" + bindPort + "/pack.zip (SHA-1: " + bundledPackSha1 + ")");
        } catch (IOException e) {
            logger.log(Level.WARNING, "启动内置材质包 HTTP 服务失败（端口 " + bindPort + " 可能被占用）", e);
        }
    }

    private void stopSelfHost() {
        if (selfHostServer != null) {
            selfHostServer.stop(0);
            selfHostServer = null;
        }
    }

    public boolean isPackLoaded(@NotNull UUID playerId) {
        return loadedPlayers.contains(playerId);
    }

    public boolean hasAnyLoadedPlayer() {
        return !loadedPlayers.isEmpty();
    }

    public void onPlayerQuit(@NotNull UUID playerId) {
        loadedPlayers.remove(playerId);
        pendingAttempts.remove(playerId);
    }

    @NotNull
    private List<String> buildMirrorList() {
        List<String> mirrors = new ArrayList<>();
        if (configManager.isResourcePackSelfHostEnabled()) {
            String pubUrl = configManager.getResourcePackSelfHostPublicUrl();
            if (!pubUrl.isBlank()) {
                mirrors.add(pubUrl);
            }
        }
        String primary = configManager.getResourcePackUrl();
        if (!primary.isBlank() && !mirrors.contains(primary)) {
            mirrors.add(primary);
        }
        for (String fb : configManager.getResourcePackFallbackUrls()) {
            if (fb != null && !fb.isBlank() && !mirrors.contains(fb.trim())) {
                mirrors.add(fb.trim());
            }
        }
        return mirrors;
    }

    @NotNull
    private String resolveSha1() {
        if (configManager.isResourcePackSelfHostEnabled() && !bundledPackSha1.isBlank()) {
            return bundledPackSha1;
        }
        String configured = configManager.getResourcePackSha1();
        if (!configured.isBlank()) {
            return configured;
        }
        return bundledPackSha1;
    }

    public void sendToPlayer(@NotNull Player player, boolean notifySender) {
        if (!player.isOnline()) return;
        List<String> mirrors = buildMirrorList();
        if (mirrors.isEmpty()) {
            if (notifySender) {
                messageService.sendRaw(player, "%prefix%&cconfig.yml 中未配置任何材质包下载地址！", Map.of());
            }
            return;
        }
        dispatchMirror(player, mirrors, 0, resolveSha1(), notifySender);
    }

    private void dispatchMirror(@NotNull Player player, @NotNull List<String> mirrors, int index, @NotNull String sha1, boolean notifySender) {
        if (!player.isOnline() || index < 0 || index >= mirrors.size()) {
            return;
        }
        String url = mirrors.get(index);
        try {
            UUID packUuid = UUID.nameUUIDFromBytes(("territorialcore:" + url + ":" + sha1).getBytes(StandardCharsets.UTF_8));
            ResourcePackInfo.Builder infoBuilder = ResourcePackInfo.resourcePackInfo()
                    .id(packUuid)
                    .uri(URI.create(url));
            if (sha1.length() == 40) {
                infoBuilder.hash(sha1);
            }
            ResourcePackRequest request = ResourcePackRequest.resourcePackRequest()
                    .packs(infoBuilder.build())
                    .prompt(messageService.parse(player, configManager.getResourcePackPrompt(), Map.of()))
                    .required(configManager.isResourcePackRequired())
                    .replace(false)
                    .build();

            pendingAttempts.put(player.getUniqueId(), new ActiveAttempt(packUuid, index, mirrors, sha1));
            player.sendResourcePacks(request);
            logger.info("已向玩家 " + player.getName() + " 下发领地核心材质包 [" + (index + 1) + "/" + mirrors.size() + "]: " + url);
            if (notifySender && index == 0) {
                messageService.sendRaw(player, "%prefix%&b已向你下发领地核心材质包，请在客户端弹窗中点击「是」加载！", Map.of());
            }
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "向玩家 " + player.getName() + " 下发材质包失败: " + url, ex);
            if (index + 1 < mirrors.size()) {
                dispatchMirror(player, mirrors, index + 1, sha1, false);
            }
        }
    }

    /**
     * 处理客户端材质包状态回报：
     * - SUCCESSFULLY_LOADED: 记录已加载并触发展示刷新
     * - FAILED_DOWNLOAD / FAILED_RELOAD / INVALID_URL: 自动切换下一条备用镜像重试；全部失败则提示并保持零黑紫保底
     */
    public void handleStatus(@NotNull PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        ActiveAttempt attempt = pendingAttempts.get(player.getUniqueId());
        if (attempt == null || !attempt.packUuid().equals(event.getID())) {
            return;
        }

        PlayerResourcePackStatusEvent.Status status = event.getStatus();
        logger.info("玩家 " + player.getName() + " 领地核心材质包状态 [" + (attempt.mirrorIndex() + 1) + "/" + attempt.mirrors().size() + "]: " + status);

        switch (status) {
            case SUCCESSFULLY_LOADED -> {
                pendingAttempts.remove(player.getUniqueId());
                boolean wasEmpty = loadedPlayers.isEmpty();
                loadedPlayers.add(player.getUniqueId());
                messageService.sendRaw(player, "%prefix%&a领地核心自定义 3D 材质包加载成功！", Map.of());
                if (wasEmpty && onFirstPackLoadedCallback != null) {
                    onFirstPackLoadedCallback.run();
                }
            }
            case FAILED_DOWNLOAD, FAILED_RELOAD, INVALID_URL -> {
                int nextIdx = attempt.mirrorIndex() + 1;
                if (nextIdx < attempt.mirrors().size()) {
                    logger.info("正在为玩家 " + player.getName() + " 自动切换备用材质包镜像 (" + (nextIdx + 1) + "/" + attempt.mirrors().size() + ")...");
                    scheduler.runAtEntityLater(player, () -> dispatchMirror(player, attempt.mirrors(), nextIdx, attempt.sha1(), false), 10L);
                } else {
                    pendingAttempts.remove(player.getUniqueId());
                    messageService.send(player, "resource-pack-failed");
                }
            }
            case DECLINED -> {
                pendingAttempts.remove(player.getUniqueId());
                messageService.sendRaw(player,
                        "%prefix%&e你未启用自定义材质包，已自动为你启用「零黑紫 3D 拼接核心」外观。输入 &b/tcore pack &e可随时重新加载材质包。",
                        Map.of());
            }
            default -> {
                // ACCEPTED / DOWNLOADED 等待最终结果
            }
        }
    }
}
