package dev.territorialcore.item;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CoreVisualSpec;
import dev.territorialcore.config.CurrencyType;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.economy.EconomyService;
import dev.territorialcore.resource.ResourcePackManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 领地核心物品生成与 PDC 识别服务：
 * 支持普通阶位领地核心、补充领地核心、CustomModelData、自定义头颅 Base64、ItemsAdder、CraftEngine。
 */
public final class CoreItemService {

    public static final String KIND_TIER = "tier";
    public static final String KIND_SUPPLEMENT = "supplement";

    private final ConfigManager configManager;
    private final MessageService messageService;
    private final EconomyService economyService;
    private final CustomBlockHook customBlockHook;
    private final ResourcePackManager resourcePackManager;

    private final NamespacedKey kindKey;
    private final NamespacedKey tierIdKey;
    private final NamespacedKey paidCurrencyKey;
    private final NamespacedKey paidAmountKey;

    public CoreItemService(
            @NotNull Plugin plugin,
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull EconomyService economyService,
            @NotNull CustomBlockHook customBlockHook,
            @NotNull ResourcePackManager resourcePackManager
    ) {
        this.configManager = configManager;
        this.messageService = messageService;
        this.economyService = economyService;
        this.customBlockHook = customBlockHook;
        this.resourcePackManager = resourcePackManager;

        this.kindKey = new NamespacedKey(plugin, "core_kind");
        this.tierIdKey = new NamespacedKey(plugin, "tier_id");
        this.paidCurrencyKey = new NamespacedKey(plugin, "paid_currency");
        this.paidAmountKey = new NamespacedKey(plugin, "paid_amount");
    }

    @NotNull
    public ItemStack createTierCoreItem(@NotNull CoreTier tier, @Nullable CurrencyType paidCurrency, double paidAmount, @Nullable Player viewer) {
        CoreVisualSpec spec = tier.visual();
        ItemStack stack = buildBaseItem(spec);

        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("%tier%", tier.displayName());
        placeholders.put("%tier_id%", tier.id());
        placeholders.put("%size%", tier.formatSize());
        placeholders.put("%price%", economyService.format(tier.currency(), tier.price()));
        placeholders.put("%refund%", tier.moneyBack() ? (int) Math.round(tier.refundRatio() * 100) + "%" : "无退款");

        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(messageService.parse(viewer, spec.displayName(), placeholders));
            if (!spec.lore().isEmpty()) {
                meta.lore(messageService.parseList(viewer, spec.lore(), placeholders));
            }
            applyVisualMeta(meta, spec, shouldUseItemModelFor(viewer));

            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(kindKey, PersistentDataType.STRING, KIND_TIER);
            pdc.set(tierIdKey, PersistentDataType.STRING, tier.id());
            if (paidCurrency != null && paidAmount > 0) {
                pdc.set(paidCurrencyKey, PersistentDataType.STRING, paidCurrency.name());
                pdc.set(paidAmountKey, PersistentDataType.DOUBLE, paidAmount);
            } else {
                pdc.set(paidCurrencyKey, PersistentDataType.STRING, CurrencyType.FREE.name());
                pdc.set(paidAmountKey, PersistentDataType.DOUBLE, 0.0);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @NotNull
    public ItemStack createSupplementCoreItem(@Nullable Player viewer) {
        CoreVisualSpec spec = configManager.getSupplementCoreVisual();
        ItemStack stack = buildBaseItem(spec);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(messageService.parse(viewer, spec.displayName(), Map.of()));
            if (!spec.lore().isEmpty()) {
                meta.lore(messageService.parseList(viewer, spec.lore(), Map.of()));
            }
            applyVisualMeta(meta, spec, shouldUseItemModelFor(viewer));

            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(kindKey, PersistentDataType.STRING, KIND_SUPPLEMENT);
            pdc.set(tierIdKey, PersistentDataType.STRING, configManager.getSupplementDefaultTierId());
            pdc.set(paidCurrencyKey, PersistentDataType.STRING, CurrencyType.FREE.name());
            pdc.set(paidAmountKey, PersistentDataType.DOUBLE, 0.0);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @NotNull
    private ItemStack buildBaseItem(@NotNull CoreVisualSpec spec) {
        ItemStack custom = customBlockHook.createCustomItemBase(spec);
        if (custom != null) {
            return custom;
        }
        if (spec.hasSkullTexture()) {
            return new ItemStack(Material.PLAYER_HEAD);
        }
        return new ItemStack(spec.fallbackMaterial());
    }

    private boolean shouldUseItemModelFor(@Nullable Player viewer) {
        if ("COMPOSITE_3D".equalsIgnoreCase(configManager.getDisplayOverlayMode())) {
            return false;
        }
        if (!configManager.isRequirePackForItemModel()) {
            return true;
        }
        if (viewer != null) {
            return resourcePackManager.isPackLoaded(viewer.getUniqueId());
        }
        return resourcePackManager.hasAnyLoadedPlayer();
    }

    private void applyVisualMeta(@NotNull ItemMeta meta, @NotNull CoreVisualSpec spec, boolean allowItemModel) {
        if (!spec.hasCraftEngine() && !spec.hasItemsAdder()) {
            if (allowItemModel && spec.hasItemModel()) {
                NamespacedKey modelKey = NamespacedKey.fromString(spec.itemModel());
                if (modelKey != null) {
                    meta.setItemModel(modelKey);
                }
            }
            if (spec.customModelData() > 0) {
                meta.setCustomModelData(spec.customModelData());
            }
        }
        if (spec.hasSkullTexture() && meta instanceof SkullMeta skullMeta) {
            UUID profileUuid = UUID.nameUUIDFromBytes(spec.skullBase64().getBytes(StandardCharsets.UTF_8));
            PlayerProfile profile = Bukkit.createProfile(profileUuid, "TCoreSkull");
            profile.setProperty(new ProfileProperty("textures", spec.skullBase64()));
            skullMeta.setPlayerProfile(profile);
        }
        if (spec.glow()) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
    }

    /**
     * 当玩家成功加载材质包后，自动把其背包内尚未绑定 item_model 的核心物品升级为自定义贴图 3D 模型。
     */
    public void upgradeInventoryItemModels(@NotNull Player player) {
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack item = player.getInventory().getItem(i);
            if (!isAnyCoreItem(item) || item == null) continue;
            CoreVisualSpec spec = isSupplementCoreItem(item)
                    ? configManager.getSupplementCoreVisual()
                    : (configManager.getTier(getTierId(item)) != null ? configManager.getTier(getTierId(item)).visual() : null);
            if (spec == null || !spec.hasItemModel() || spec.hasCraftEngine() || spec.hasItemsAdder()) continue;
            ItemMeta meta = item.getItemMeta();
            if (meta == null) continue;
            NamespacedKey modelKey = NamespacedKey.fromString(spec.itemModel());
            if (modelKey != null) {
                meta.setItemModel(modelKey);
                item.setItemMeta(meta);
            }
        }
    }

    /**
     * 生成供 ItemDisplay 实体在世界中渲染的纯净 3D 核心模型物品，可指定覆盖 itemModel 后缀（如 _pedestal / _crystal）。
     */
    @NotNull
    public ItemStack createDisplayItem(@NotNull CoreVisualSpec spec, @Nullable String modelSuffix) {
        ItemStack stack = buildBaseItem(spec);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (!spec.hasCraftEngine() && !spec.hasItemsAdder()) {
                if (spec.hasItemModel()) {
                    String modelStr = (modelSuffix != null && !modelSuffix.isEmpty())
                            ? spec.itemModel() + modelSuffix
                            : spec.itemModel();
                    NamespacedKey modelKey = NamespacedKey.fromString(modelStr);
                    if (modelKey != null) {
                        meta.setItemModel(modelKey);
                    }
                }
                if (spec.customModelData() > 0) {
                    meta.setCustomModelData(spec.customModelData());
                }
            }
            if (spec.hasSkullTexture() && meta instanceof SkullMeta skullMeta) {
                UUID profileUuid = UUID.nameUUIDFromBytes(spec.skullBase64().getBytes(StandardCharsets.UTF_8));
                PlayerProfile profile = Bukkit.createProfile(profileUuid, "TCoreSkull");
                profile.setProperty(new ProfileProperty("textures", spec.skullBase64()));
                skullMeta.setPlayerProfile(profile);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @NotNull
    public ItemStack createDisplayItem(@NotNull CoreVisualSpec spec) {
        return createDisplayItem(spec, null);
    }

    public boolean isAnyCoreItem(@Nullable ItemStack item) {
        return getCoreKind(item) != null;
    }

    public boolean isTierCoreItem(@Nullable ItemStack item) {
        return KIND_TIER.equals(getCoreKind(item));
    }

    public boolean isSupplementCoreItem(@Nullable ItemStack item) {
        return KIND_SUPPLEMENT.equals(getCoreKind(item));
    }

    @Nullable
    public String getCoreKind(@Nullable ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return null;
        }
        return item.getItemMeta().getPersistentDataContainer().get(kindKey, PersistentDataType.STRING);
    }

    @Nullable
    public String getTierId(@Nullable ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return null;
        }
        return item.getItemMeta().getPersistentDataContainer().get(tierIdKey, PersistentDataType.STRING);
    }

    @NotNull
    public CurrencyType getPaidCurrency(@Nullable ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return CurrencyType.FREE;
        }
        String raw = item.getItemMeta().getPersistentDataContainer().get(paidCurrencyKey, PersistentDataType.STRING);
        return CurrencyType.fromString(raw);
    }

    public double getPaidAmount(@Nullable ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return 0.0;
        }
        Double amount = item.getItemMeta().getPersistentDataContainer().get(paidAmountKey, PersistentDataType.DOUBLE);
        return amount != null ? Math.max(0.0, amount) : 0.0;
    }

    public void giveOrDrop(@NotNull Player player, @NotNull ItemStack item) {
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
        if (!overflow.isEmpty()) {
            overflow.values().forEach(rem -> player.getWorld().dropItemNaturally(player.getLocation(), rem));
        }
    }
}
