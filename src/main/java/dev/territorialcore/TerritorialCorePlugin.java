package dev.territorialcore;

import dev.territorialcore.command.TCoreCommand;
import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.gui.GuiManager;
import dev.territorialcore.hologram.HologramManager;
import dev.territorialcore.item.CoreDisplayManager;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.item.CustomBlockHook;
import dev.territorialcore.listener.CoreInteractionListener;
import dev.territorialcore.listener.TerritorySyncListener;
import dev.territorialcore.resource.ResourcePackManager;
import dev.territorialcore.scheduler.PlatformScheduler;
import dev.territorialcore.service.ActionExecutor;
import dev.territorialcore.service.CoreService;
import dev.territorialcore.service.ParticlePreviewService;
import dev.territorialcore.storage.CoreRepository;
import dev.territorialcore.storage.SqliteCoreRepository;
import dev.territorialcore.territory.TerritoryProvider;
import dev.territorialcore.territory.TerritoryProviderFactory;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.logging.Level;

/**
 * TerritorialCore 插件主入口。
 */
public final class TerritorialCorePlugin extends JavaPlugin {

    private PlatformScheduler scheduler;
    private ConfigManager configManager;
    private MessageService messageService;
    private CoreRepository repository;
    private volatile TerritoryProvider territoryProvider;
    private EconomyService economyService;
    private CustomBlockHook customBlockHook;
    private ResourcePackManager resourcePackManager;
    private CoreItemService itemService;
    private CoreDisplayManager displayManager;
    private HologramManager hologramManager;
    private ActionExecutor actionExecutor;
    private ParticlePreviewService previewService;
    private CoreService coreService;
    private GuiManager guiManager;
    private CoreInteractionListener interactionListener;

    @Override
    public void onEnable() {
        this.scheduler = new PlatformScheduler(this);
        this.configManager = new ConfigManager(this);
        this.configManager.reload();
        this.messageService = new MessageService(configManager);

        // 初始化 SQLite 仓库
        this.repository = new SqliteCoreRepository(new File(getDataFolder(), "data/cores.db"), getLogger());
        try {
            this.repository.init();
            getLogger().info("SQLite 核心仓库初始化完成，已加载 " + repository.findAll().size() + " 个领地核心。");
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "初始化 SQLite 数据库失败，插件将禁用！", e);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        // 检测领地前置适配层
        this.territoryProvider = TerritoryProviderFactory.create(configManager, scheduler, getLogger());

        // 经济、自定义物品与方块钩子、材质包与全息系统
        this.economyService = new EconomyService(configManager, getLogger());
        this.customBlockHook = new CustomBlockHook(getLogger());
        this.resourcePackManager = new ResourcePackManager(this, configManager, messageService, scheduler);
        this.resourcePackManager.startOrReload();
        this.itemService = new CoreItemService(this, configManager, messageService, economyService, customBlockHook, resourcePackManager);
        this.displayManager = new CoreDisplayManager(this, configManager, itemService, customBlockHook, resourcePackManager, scheduler, repository);
        this.resourcePackManager.setOnFirstPackLoadedCallback(() -> displayManager.reloadAll());
        this.hologramManager = new HologramManager(this, configManager, messageService, scheduler, repository);
        this.actionExecutor = new ActionExecutor(messageService, scheduler);
        this.previewService = new ParticlePreviewService(configManager, itemService, scheduler, () -> this.territoryProvider);

        this.coreService = new CoreService(
                configManager,
                messageService,
                repository,
                economyService,
                itemService,
                customBlockHook,
                displayManager,
                hologramManager,
                actionExecutor,
                previewService,
                scheduler,
                () -> this.territoryProvider
        );

        this.guiManager = new GuiManager(
                configManager,
                messageService,
                economyService,
                itemService,
                repository,
                coreService,
                scheduler
        );

        // 注册事件监听器
        this.interactionListener = new CoreInteractionListener(
                configManager, messageService, repository, itemService, displayManager,
                coreService, hologramManager, guiManager, resourcePackManager, scheduler
        );
        Bukkit.getPluginManager().registerEvents(interactionListener, this);
        Bukkit.getPluginManager().registerEvents(guiManager, this);
        TerritorySyncListener.registerIfAvailable(this, coreService);

        // 注册主指令
        PluginCommand cmd = getCommand("tcore");
        if (cmd != null) {
            TCoreCommand executor = new TCoreCommand(
                    this, configManager, messageService, itemService, repository, coreService, guiManager, interactionListener
            );
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        }

        // 启动 3D 方块覆盖、全息显示与粒子预览
        this.displayManager.reloadAll();
        this.hologramManager.reloadAll();
        this.previewService.start();

        getLogger().info("TerritorialCore v" + getPluginMeta().getVersion() + " 已成功启动！(领地适配: "
                + (territoryProvider != null ? territoryProvider.getName() : "未检测到")
                + " | 全息引擎: " + hologramManager.getActiveProviderName() + ")");
    }

    @Override
    public void onDisable() {
        if (previewService != null) {
            previewService.stop();
        }
        if (hologramManager != null) {
            hologramManager.shutdown();
        }
        if (displayManager != null) {
            displayManager.removeAll();
        }
        if (resourcePackManager != null) {
            resourcePackManager.shutdown();
        }
        if (scheduler != null) {
            scheduler.cancelAll();
        }
        if (repository != null) {
            repository.close();
        }
    }

    public void reloadPlugin() {
        configManager.reload();
        economyService.hookProviders();
        this.territoryProvider = TerritoryProviderFactory.create(configManager, scheduler, getLogger());
        resourcePackManager.startOrReload();
        displayManager.reloadAll();
        hologramManager.reloadAll();
        previewService.start();
    }
}
