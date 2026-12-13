package dev.territorialcore.config;

import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 统一配置管理器：负责 config.yml / cores.yml / gui.yml / messages.yml 的加载与热重载。
 */
public final class ConfigManager {

    private final Plugin plugin;

    private YamlConfiguration mainConfig;
    private YamlConfiguration coresConfig;
    private YamlConfiguration guiConfig;
    private YamlConfiguration messagesConfig;

    private final Map<String, CoreTier> tiers = new LinkedHashMap<>();
    private final List<DisableRegion> disableRegions = new ArrayList<>();
    private Set<String> disabledWorlds = Collections.emptySet();
    private List<String> globalSuccessActions = Collections.emptyList();
    private List<String> defaultHologramLines = Collections.emptyList();
    private CoreVisualSpec supplementCoreVisual;

    public ConfigManager(@NotNull Plugin plugin) {
        this.plugin = plugin;
    }

    public void reload() {
        ensureDefaultFile("config.yml");
        ensureDefaultFile("cores.yml");
        ensureDefaultFile("gui.yml");
        ensureDefaultFile("messages.yml");

        this.mainConfig = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "config.yml"));
        this.coresConfig = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "cores.yml"));
        this.guiConfig = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "gui.yml"));
        this.messagesConfig = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "messages.yml"));

        this.disabledWorlds = mainConfig.getStringList("placement.disabled-worlds").stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        this.globalSuccessActions = mainConfig.getStringList("actions.default-success");
        this.defaultHologramLines = mainConfig.getStringList("hologram.default-lines");

        loadDisableRegions();
        loadSupplementVisual();
        loadCoreTiers();
    }

    private void ensureDefaultFile(@NotNull String resourceName) {
        File file = new File(plugin.getDataFolder(), resourceName);
        if (!file.exists()) {
            plugin.saveResource(resourceName, false);
        }
    }

    private void loadDisableRegions() {
        disableRegions.clear();
        ConfigurationSection section = mainConfig.getConfigurationSection("placement.disable-range");
        if (section == null) {
            return;
        }
        for (String worldName : section.getKeys(false)) {
            for (String expr : section.getStringList(worldName)) {
                DisableRegion parsed = DisableRegion.parse(worldName, expr);
                if (parsed != null) {
                    disableRegions.add(parsed);
                } else {
                    plugin.getLogger().warning("禁放区域格式无效，已忽略: " + worldName + " -> " + expr);
                }
            }
        }
    }

    private void loadSupplementVisual() {
        ConfigurationSection sec = coresConfig.getConfigurationSection("supplement-core");
        if (sec == null) {
            this.supplementCoreVisual = new CoreVisualSpec(
                    Material.LODESTONE,
                    10004,
                    "territorialcore:core_supplement",
                    true,
                    Material.BARRIER,
                    null,
                    null,
                    null,
                    "<gradient:#a855f7:#6366f1><bold>补充领地核心</bold></gradient>",
                    List.of(
                            "&7放置在你已拥有但尚未绑定核心的领地内",
                            "&7即可快速绑定并开启核心右键管理功能！"
                    ),
                    true
            );
            return;
        }
        this.supplementCoreVisual = parseVisual(sec, Material.LODESTONE, "补充领地核心");
    }

    private void loadCoreTiers() {
        tiers.clear();
        ConfigurationSection section = coresConfig.getConfigurationSection("cores");
        if (section == null) {
            plugin.getLogger().warning("cores.yml 中未找到 cores 配置节！");
            return;
        }

        List<CoreTier> loaded = new ArrayList<>();
        int index = 0;
        for (String id : section.getKeys(false)) {
            ConfigurationSection c = section.getConfigurationSection(id);
            if (c == null) continue;

            String displayName = c.getString("display-name", id);
            int order = c.getInt("order", index++);
            int sizeX = Math.max(3, c.getInt("size.x", 16));
            int sizeY = Math.max(3, c.getInt("size.y", 16));
            int sizeZ = Math.max(3, c.getInt("size.z", 16));
            boolean ignoreY = c.getBoolean("size.ignore-y", true);

            CurrencyType currency = CurrencyType.fromString(c.getString("economy.currency", "VAULT"));
            double price = Math.max(0.0, c.getDouble("economy.price", 1000.0));
            boolean moneyBack = c.getBoolean("economy.money-back", true);
            double refundRatio = Math.max(0.0, Math.min(1.0, c.getDouble("economy.refund-ratio", 0.8)));
            boolean returnItemOnRecycle = c.getBoolean("economy.return-item-on-recycle", true);

            String nextTierId = c.getString("upgrade.next-tier", "");
            if (nextTierId != null && nextTierId.isBlank()) {
                nextTierId = null;
            }
            String upgradeCurrencyRaw = c.getString("upgrade.currency", "");
            CurrencyType upgradeCurrency = (upgradeCurrencyRaw == null || upgradeCurrencyRaw.isBlank())
                    ? null
                    : CurrencyType.fromString(upgradeCurrencyRaw);
            double upgradePrice = Math.max(0.0, c.getDouble("upgrade.price", 0.0));
            double expandMultiplier = Math.max(0.01, c.getDouble("expand.multiplier", 1.0));

            int shopSlot = c.getInt("shop.slot", -1);
            boolean showInShop = c.getBoolean("shop.enabled", true);
            String placePermission = c.getString("permission", "");

            ConfigurationSection visualSec = c.getConfigurationSection("item");
            CoreVisualSpec visual = visualSec != null
                    ? parseVisual(visualSec, Material.BEACON, displayName)
                    : new CoreVisualSpec(Material.BEACON, 0, null, true, Material.BARRIER, null, null, null, displayName, List.of(), true);

            List<String> hologramLines = c.isList("hologram.lines")
                    ? c.getStringList("hologram.lines")
                    : defaultHologramLines;
            double hologramOffsetY = c.getDouble("hologram.offset-y", getDefaultHologramOffsetY());

            Map<String, Boolean> defaultFlags = new LinkedHashMap<>();
            ConfigurationSection flagsSec = c.getConfigurationSection("default-flags");
            if (flagsSec != null) {
                for (String flagKey : flagsSec.getKeys(false)) {
                    defaultFlags.put(flagKey, flagsSec.getBoolean(flagKey));
                }
            }

            List<String> successActions = c.isList("actions.success")
                    ? c.getStringList("actions.success")
                    : globalSuccessActions;

            List<String> requiredBreakTools = c.getStringList("break.required-tools").stream()
                    .map(s -> s.toUpperCase(Locale.ROOT))
                    .toList();

            loaded.add(new CoreTier(
                    id,
                    displayName,
                    order,
                    sizeX,
                    sizeY,
                    sizeZ,
                    ignoreY,
                    currency,
                    price,
                    moneyBack,
                    refundRatio,
                    returnItemOnRecycle,
                    nextTierId,
                    upgradeCurrency,
                    upgradePrice,
                    expandMultiplier,
                    shopSlot,
                    showInShop,
                    placePermission,
                    visual,
                    hologramLines,
                    hologramOffsetY,
                    defaultFlags,
                    successActions,
                    requiredBreakTools
            ));
        }

        loaded.sort(Comparator.comparingInt(CoreTier::order));
        for (CoreTier tier : loaded) {
            tiers.put(tier.id().toLowerCase(Locale.ROOT), tier);
        }
    }

    @NotNull
    private CoreVisualSpec parseVisual(@NotNull ConfigurationSection sec, @NotNull Material defaultMat, @NotNull String defaultName) {
        Material material = Material.matchMaterial(sec.getString("material", defaultMat.name()));
        if (material == null || !material.isBlock()) {
            material = defaultMat;
        }
        int customModelData = sec.getInt("custom-model-data", 0);
        String itemModel = sec.getString("item-model", "");
        boolean displayOverlay = sec.getBoolean("display-overlay", isDefaultDisplayOverlayEnabled());
        Material overlayBase = Material.matchMaterial(sec.getString("overlay-base-material", getDefaultOverlayBaseMaterial().name()));
        if (overlayBase == null || !overlayBase.isBlock()) {
            overlayBase = Material.BARRIER;
        }
        String skullBase64 = sec.getString("skull-base64", "");
        String itemsAdderId = sec.getString("itemsadder-id", "");
        String craftEngineId = sec.getString("craftengine-id", "");
        String name = sec.getString("name", defaultName);
        List<String> lore = sec.getStringList("lore");
        boolean glow = sec.getBoolean("glow", false);
        return new CoreVisualSpec(
                material, customModelData, itemModel, displayOverlay, overlayBase,
                skullBase64, itemsAdderId, craftEngineId, name, lore, glow
        );
    }

    // ---- 基础配置读取 ----

    @NotNull
    public String getPrefix() {
        return messagesConfig.getString("prefix", "<gradient:#38bdf8:#6366f1>[领地核心]</gradient> &r");
    }

    @Nullable
    public String getMessage(@NotNull String key) {
        return messagesConfig.getString("messages." + key);
    }

    @NotNull
    public String getTerritoryProviderPreference() {
        return mainConfig.getString("territory.provider", "auto").toLowerCase(Locale.ROOT);
    }

    @NotNull
    public String getTerritoryNameTemplate() {
        return mainConfig.getString("territory.name-template", "%player%_%tier%_%index%");
    }

    public int getMaxCoresPerPlayer() {
        return mainConfig.getInt("placement.max-cores-per-player", 3);
    }

    public boolean isWorldDisabled(@NotNull String worldName) {
        return disabledWorlds.contains(worldName.toLowerCase(Locale.ROOT));
    }

    @NotNull
    public List<DisableRegion> getDisableRegions() {
        return Collections.unmodifiableList(disableRegions);
    }

    public int getBreakConfirmSeconds() {
        return Math.max(0, mainConfig.getInt("break.confirm-seconds", 5));
    }

    public boolean isProtectFromExplosions() {
        return mainConfig.getBoolean("protection.prevent-explosions", true);
    }

    public boolean isProtectFromPistons() {
        return mainConfig.getBoolean("protection.prevent-pistons", true);
    }

    public boolean isPreventShrinkMoneyExploit() {
        return mainConfig.getBoolean("protection.prevent-shrink-refund-exploit", true);
    }

    public int getMoveTimeoutSeconds() {
        return Math.max(10, mainConfig.getInt("move.timeout-seconds", 60));
    }

    // ---- 自定义方块外观覆盖 (ItemDisplay) ----

    public boolean isDefaultDisplayOverlayEnabled() {
        return mainConfig.getBoolean("custom-block.display-overlay.enabled", true);
    }

    @NotNull
    public Material getDefaultOverlayBaseMaterial() {
        Material mat = Material.matchMaterial(mainConfig.getString("custom-block.display-overlay.base-material", "BARRIER"));
        return (mat != null && mat.isBlock()) ? mat : Material.BARRIER;
    }

    public boolean isDisplayOverlayRotateEnabled() {
        return mainConfig.getBoolean("custom-block.display-overlay.ambient-glow", true);
    }

    @NotNull
    public String getDisplayOverlayMode() {
        return mainConfig.getString("custom-block.display-overlay.mode", "AUTO").trim().toUpperCase(Locale.ROOT);
    }

    public boolean isRequirePackForItemModel() {
        return mainConfig.getBoolean("custom-block.require-pack-for-item-model", true);
    }

    // ---- 资源包自动下发配置 ----

    public boolean isResourcePackAutoSendEnabled() {
        return mainConfig.getBoolean("resource-pack.enabled", true);
    }

    @NotNull
    public String getResourcePackUrl() {
        return mainConfig.getString("resource-pack.url", "").trim();
    }

    @NotNull
    public List<String> getResourcePackFallbackUrls() {
        return mainConfig.getStringList("resource-pack.fallback-urls");
    }

    @NotNull
    public String getResourcePackSha1() {
        return mainConfig.getString("resource-pack.sha1", "").trim();
    }

    public boolean isResourcePackSelfHostEnabled() {
        return mainConfig.getBoolean("resource-pack.self-host.enabled", false);
    }

    @NotNull
    public String getResourcePackSelfHostBindHost() {
        return mainConfig.getString("resource-pack.self-host.bind-host", "0.0.0.0").trim();
    }

    public int getResourcePackSelfHostBindPort() {
        return mainConfig.getInt("resource-pack.self-host.bind-port", 25590);
    }

    @NotNull
    public String getResourcePackSelfHostPublicUrl() {
        return mainConfig.getString("resource-pack.self-host.public-url", "").trim();
    }

    public boolean isResourcePackRequired() {
        return mainConfig.getBoolean("resource-pack.required", false);
    }

    @NotNull
    public String getResourcePackPrompt() {
        return mainConfig.getString("resource-pack.prompt",
                "<gradient:#38bdf8:#6366f1><bold>TerritorialCore</bold></gradient> &f请加载轻量化核心材质包以正常显示自定义 3D 领地核心方块！");
    }

    // ---- 自定义方向扩展配置 ----

    public boolean isCustomExpandEnabled() {
        return mainConfig.getBoolean("custom-expand.enabled", true);
    }

    @NotNull
    public ExpandFormulaMode getCustomExpandFormula() {
        return ExpandFormulaMode.fromString(mainConfig.getString("custom-expand.formula", "PER_AREA"));
    }

    @NotNull
    public CurrencyType getCustomExpandCurrency() {
        return CurrencyType.fromString(mainConfig.getString("custom-expand.currency", "VAULT"));
    }

    public double getCustomExpandBasePrice() {
        return Math.max(0.0, mainConfig.getDouble("custom-expand.base-price", 10.0));
    }

    public double getCustomExpandGlobalMultiplier() {
        return Math.max(0.01, mainConfig.getDouble("custom-expand.multiplier", 1.0));
    }

    public int getCustomExpandCountdownSeconds() {
        return Math.max(1, Math.min(15, mainConfig.getInt("custom-expand.countdown-seconds", 3)));
    }

    public int getCustomExpandInputTimeoutSeconds() {
        return Math.max(10, mainConfig.getInt("custom-expand.input-timeout-seconds", 30));
    }

    public int getCustomExpandMinBlocks() {
        return Math.max(1, mainConfig.getInt("custom-expand.min-blocks", 1));
    }

    /** 单次允许扩展最大格数；<= 0 表示不限制 */
    public int getCustomExpandMaxBlocksPerOp() {
        return mainConfig.getInt("custom-expand.max-blocks-per-operation", 512);
    }

    /** 扩展后单边最大长度；<= 0 表示不限制 */
    public int getCustomExpandMaxTerritorySpan() {
        return mainConfig.getInt("custom-expand.max-territory-span", 2048);
    }

    public boolean isCustomExpandAddToRefund() {
        return mainConfig.getBoolean("custom-expand.add-to-refund", true);
    }

    public boolean isCustomExpandAllowVertical() {
        return mainConfig.getBoolean("custom-expand.allow-vertical-when-not-ignore-y", true);
    }

    // ---- 全面替换原版领地插件指令配置 ----

    public boolean isCommandOverrideEnabled() {
        return mainConfig.getBoolean("command-override.enabled", false);
    }

    @NotNull
    public Set<String> getBlockedNativeCommands() {
        List<String> list = mainConfig.getStringList("command-override.blocked-commands");
        if (list.isEmpty()) {
            return Set.of("res", "residence", "resadmin", "rc", "dom", "dominion");
        }
        return list.stream().map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    @NotNull
    public List<String> getWhitelistedNativeCommandPrefixes() {
        return mainConfig.getStringList("command-override.whitelist-prefixes").stream()
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public boolean isDisplayAnimationEnabled() {
        return mainConfig.getBoolean("custom-block.display-overlay.animate-crystal", true);
    }

    public boolean isHologramEnabledByDefault() {
        return mainConfig.getBoolean("hologram.enabled", true);
    }

    @NotNull
    public String getHologramProviderPreference() {
        return mainConfig.getString("hologram.provider", "auto").toLowerCase(Locale.ROOT);
    }

    public double getDefaultHologramOffsetY() {
        return mainConfig.getDouble("hologram.offset-y", 1.75);
    }

    public boolean isPreviewEnabled() {
        return mainConfig.getBoolean("preview.enabled", true);
    }

    public boolean isPreviewRequireSneak() {
        return mainConfig.getBoolean("preview.require-sneak", false);
    }

    public long getPreviewIntervalTicks() {
        return Math.max(5L, mainConfig.getLong("preview.interval-ticks", 15L));
    }

    public int getGuiHighlightSeconds() {
        return Math.max(3, mainConfig.getInt("preview.gui-highlight-seconds", 15));
    }

    public double getPreviewParticleStep() {
        return Math.max(0.5, mainConfig.getDouble("preview.particle-step", 1.0));
    }

    @NotNull
    public Particle getPreviewValidParticle() {
        return parseParticle(mainConfig.getString("preview.valid-particle", "HAPPY_VILLAGER"), Particle.HAPPY_VILLAGER);
    }

    @NotNull
    public Particle getPreviewConflictParticle() {
        return parseParticle(mainConfig.getString("preview.conflict-particle", "FLAME"), Particle.FLAME);
    }

    @NotNull
    public Particle getHighlightParticle() {
        return parseParticle(mainConfig.getString("preview.highlight-particle", "END_ROD"), Particle.END_ROD);
    }

    private Particle parseParticle(@Nullable String name, @NotNull Particle fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        try {
            return Particle.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    @NotNull
    public String getCurrencyDisplayName(@NotNull CurrencyType type) {
        String key = "economy.currency-names." + type.name().toLowerCase(Locale.ROOT);
        return mainConfig.getString(key, type.getDefaultDisplayName());
    }

    @NotNull
    public String getNativeManageCommand(@NotNull String providerName) {
        return mainConfig.getString("territory.native-commands." + providerName.toLowerCase(Locale.ROOT) + ".manage",
                providerName.equalsIgnoreCase("dominion") ? "dom manage %territory%" : "res set %territory%");
    }

    @NotNull
    public String getNativeMembersCommand(@NotNull String providerName) {
        return mainConfig.getString("territory.native-commands." + providerName.toLowerCase(Locale.ROOT) + ".members",
                providerName.equalsIgnoreCase("dominion") ? "dom member list %territory%" : "res padd %territory%");
    }

    @NotNull
    public CoreVisualSpec getSupplementCoreVisual() {
        return supplementCoreVisual;
    }

    @NotNull
    public String getSupplementDefaultTierId() {
        String id = coresConfig.getString("supplement-core.default-tier", "");
        if (!id.isBlank() && tiers.containsKey(id.toLowerCase(Locale.ROOT))) {
            return tiers.get(id.toLowerCase(Locale.ROOT)).id();
        }
        return tiers.values().stream().findFirst().map(CoreTier::id).orElse("tier1");
    }

    @Nullable
    public CoreTier getTier(@Nullable String id) {
        if (id == null) return null;
        return tiers.get(id.toLowerCase(Locale.ROOT));
    }

    @NotNull
    public Collection<CoreTier> getAllTiers() {
        return Collections.unmodifiableCollection(tiers.values());
    }

    @NotNull
    public YamlConfiguration getGuiConfig() {
        return guiConfig;
    }

    @NotNull
    public YamlConfiguration getMainConfig() {
        return mainConfig;
    }

    @NotNull
    public Map<String, String> buildCorePlaceholders(@NotNull dev.territorialcore.model.PlacedCore core, @Nullable CoreTier tier) {
        Map<String, String> map = new HashMap<>();
        map.put("%territory%", core.getTerritoryName());
        map.put("%owner%", core.getOwnerName());
        map.put("%tier%", tier != null ? tier.displayName() : core.getTierId());
        map.put("%tier_id%", core.getTierId());
        map.put("%size%", tier != null ? tier.formatSize() : "未知");
        map.put("%world%", core.getWorldName());
        map.put("%x%", String.valueOf(core.getX()));
        map.put("%y%", String.valueOf(core.getY()));
        map.put("%z%", String.valueOf(core.getZ()));
        map.put("%provider%", core.getProviderName());
        map.put("%hologram%", core.isHologramEnabled() ? "&a开启" : "&c关闭");
        return map;
    }
}
