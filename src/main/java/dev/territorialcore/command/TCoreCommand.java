package dev.territorialcore.command;

import dev.territorialcore.TerritorialCorePlugin;
import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CoreTier;
import dev.territorialcore.config.CurrencyType;
import dev.territorialcore.config.MessageService;
import dev.territorialcore.gui.GuiManager;
import dev.territorialcore.item.CoreItemService;
import dev.territorialcore.listener.CoreInteractionListener;
import dev.territorialcore.model.PlacedCore;
import dev.territorialcore.service.CoreService;
import dev.territorialcore.storage.CoreRepository;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * /tcore 主指令与 Tab 补全实现。
 */
public final class TCoreCommand implements CommandExecutor, TabCompleter {

    private final TerritorialCorePlugin plugin;
    private final ConfigManager configManager;
    private final MessageService messageService;
    private final CoreItemService itemService;
    private final CoreRepository repository;
    private final CoreService coreService;
    private final GuiManager guiManager;
    private final CoreInteractionListener interactionListener;

    public TCoreCommand(
            @NotNull TerritorialCorePlugin plugin,
            @NotNull ConfigManager configManager,
            @NotNull MessageService messageService,
            @NotNull CoreItemService itemService,
            @NotNull CoreRepository repository,
            @NotNull CoreService coreService,
            @NotNull GuiManager guiManager,
            @NotNull CoreInteractionListener interactionListener
    ) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.messageService = messageService;
        this.itemService = itemService;
        this.repository = repository;
        this.coreService = coreService;
        this.guiManager = guiManager;
        this.interactionListener = interactionListener;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sendHelp(sender, label);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "shop" -> handleShop(sender);
            case "list" -> handleList(sender);
            case "give" -> handleGive(sender, args);
            case "info" -> handleInfo(sender);
            case "tp" -> handleTp(sender, args);
            case "move" -> handleMove(sender, args);
            case "pack" -> handlePack(sender);
            case "reload" -> handleReload(sender);
            default -> sendHelp(sender, label);
        }
        return true;
    }

    private void handleShop(@NotNull CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messageService.send(sender, "player-only");
            return;
        }
        if (!player.hasPermission("territorialcore.shop")) {
            messageService.send(player, "no-permission");
            return;
        }
        guiManager.openShopMenu(player);
    }

    private void handleList(@NotNull CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messageService.send(sender, "player-only");
            return;
        }
        guiManager.openMyCoresMenu(player);
    }

    private void handleGive(@NotNull CommandSender sender, @NotNull String[] args) {
        if (!sender.hasPermission("territorialcore.give") && !sender.hasPermission("territorialcore.admin")) {
            messageService.send(sender, "no-permission");
            return;
        }
        if (args.length < 3) {
            messageService.sendRaw(sender, "%prefix%&c用法: /tcore give <玩家> <阶位ID|supplement> [数量]", Map.of());
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            messageService.send(sender, "player-not-found", Map.of("%player%", args[1]));
            return;
        }
        String tierArg = args[2];
        int amount = 1;
        if (args.length >= 4) {
            try {
                amount = Math.max(1, Math.min(64, Integer.parseInt(args[3])));
            } catch (NumberFormatException ignored) {
                amount = 1;
            }
        }

        if ("supplement".equalsIgnoreCase(tierArg)) {
            ItemStack item = itemService.createSupplementCoreItem(target);
            item.setAmount(amount);
            itemService.giveOrDrop(target, item);
            messageService.send(sender, "give-success", Map.of(
                    "%player%", target.getName(),
                    "%tier%", "补充领地核心",
                    "%amount%", String.valueOf(amount)
            ));
            return;
        }

        CoreTier tier = configManager.getTier(tierArg);
        if (tier == null) {
            messageService.send(sender, "invalid-tier");
            return;
        }
        ItemStack item = itemService.createTierCoreItem(tier, CurrencyType.FREE, 0.0, target);
        item.setAmount(amount);
        itemService.giveOrDrop(target, item);
        messageService.send(sender, "give-success", Map.of(
                "%player%", target.getName(),
                "%tier%", tier.displayName(),
                "%amount%", String.valueOf(amount)
        ));
    }

    private void handleInfo(@NotNull CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messageService.sendRaw(sender, "%prefix%&7当前已加载核心总数: &b" + repository.findAll().size()
                    + " &7| 领地适配: &a" + (coreService.getTerritoryProvider() != null ? coreService.getTerritoryProvider().getName() : "无"), Map.of());
            return;
        }
        Block target = player.getTargetBlockExact(8);
        Optional<PlacedCore> opt = Optional.empty();
        if (target != null) {
            opt = repository.findByLocation(target.getWorld().getName(), target.getX(), target.getY(), target.getZ());
        }
        if (opt.isEmpty()) {
            var provider = coreService.getTerritoryProvider();
            if (provider != null) {
                var t = provider.getTerritoryAt(player.getLocation());
                if (t.isPresent()) {
                    opt = repository.findByTerritoryId(t.get().id());
                    if (opt.isEmpty()) {
                        opt = repository.findByTerritoryName(t.get().name());
                    }
                }
            }
        }
        if (opt.isEmpty()) {
            messageService.send(player, "core-not-found");
            return;
        }
        PlacedCore core = opt.get();
        CoreTier tier = configManager.getTier(core.getTierId());
        Map<String, String> ph = configManager.buildCorePlaceholders(core, tier);
        messageService.sendRaw(player, "&8&m------&r <gradient:#38bdf8:#818cf8>领地核心信息</gradient> &8&m------", ph);
        messageService.sendRaw(player, "&7领地名称: &f%territory% &8(%provider%)", ph);
        messageService.sendRaw(player, "&7领地主人: &e%owner%", ph);
        messageService.sendRaw(player, "&7核心阶位: &b%tier% &8[%size%]", ph);
        messageService.sendRaw(player, "&7核心坐标: &f%world% (%x%, %y%, %z%)", ph);
        messageService.sendRaw(player, "&7悬浮全息: %hologram%", ph);
    }

    private void handleTp(@NotNull CommandSender sender, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            messageService.send(sender, "player-only");
            return;
        }
        if (args.length < 2) {
            List<PlacedCore> owned = coreService.getPlayerCores(player.getUniqueId());
            if (owned.size() == 1) {
                coreService.teleportToCore(player, owned.getFirst());
            } else {
                guiManager.openMyCoresMenu(player);
            }
            return;
        }
        Optional<PlacedCore> opt = repository.findByTerritoryName(args[1]);
        if (opt.isEmpty()) {
            messageService.send(player, "core-not-found");
            return;
        }
        PlacedCore core = opt.get();
        if (!coreService.canManage(player, core)) {
            messageService.send(player, "not-core-owner");
            return;
        }
        coreService.teleportToCore(player, core);
    }

    private void handleMove(@NotNull CommandSender sender, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            messageService.send(sender, "player-only");
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("cancel")) {
            if (!coreService.cancelMoveMode(player)) {
                messageService.send(player, "not-in-move-mode");
            }
            return;
        }
        messageService.sendRaw(player, "%prefix%&7请右键领地核心在管理菜单中点击「领地内移动核心」，或输入 &e/tcore move cancel &7取消移动模式。", Map.of());
    }

    private void handlePack(@NotNull CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messageService.send(sender, "player-only");
            return;
        }
        interactionListener.sendResourcePackTo(player, true);
    }

    private void handleReload(@NotNull CommandSender sender) {
        if (!sender.hasPermission("territorialcore.reload") && !sender.hasPermission("territorialcore.admin")) {
            messageService.send(sender, "no-permission");
            return;
        }
        plugin.reloadPlugin();
        messageService.send(sender, "reload-success");
    }

    private void sendHelp(@NotNull CommandSender sender, @NotNull String label) {
        messageService.sendRaw(sender, "&8&m---------&r <gradient:#38bdf8:#6366f1><bold>TerritorialCore 领地核心</bold></gradient> &8&m---------", Map.of());
        messageService.sendRaw(sender, "&b/" + label + " shop &8- &7打开领地核心商店", Map.of());
        messageService.sendRaw(sender, "&b/" + label + " list &8- &7查看与管理我的领地核心", Map.of());
        messageService.sendRaw(sender, "&b/" + label + " tp [领地名] &8- &7传送至核心领地", Map.of());
        messageService.sendRaw(sender, "&b/" + label + " info &8- &7查看准星或当前所在核心信息", Map.of());
        messageService.sendRaw(sender, "&b/" + label + " move cancel &8- &7取消核心移动模式", Map.of());
        messageService.sendRaw(sender, "&b/" + label + " pack &8- &7手动重新加载领地核心材质包", Map.of());
        if (sender.hasPermission("territorialcore.admin") || sender.hasPermission("territorialcore.give")) {
            messageService.sendRaw(sender, "&e/" + label + " give <玩家> <阶位ID|supplement> [数量] &8- &7发放核心物品", Map.of());
            messageService.sendRaw(sender, "&e/" + label + " reload &8- &7热重载全部配置文件", Map.of());
        }
    }

    @Override
    @Nullable
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        List<String> candidates = new ArrayList<>();
        if (args.length == 1) {
            candidates.addAll(List.of("shop", "list", "tp", "info", "move", "pack", "help"));
            if (sender.hasPermission("territorialcore.give") || sender.hasPermission("territorialcore.admin")) {
                candidates.add("give");
            }
            if (sender.hasPermission("territorialcore.reload") || sender.hasPermission("territorialcore.admin")) {
                candidates.add("reload");
            }
        } else if (args.length == 2) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "give" -> {
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        candidates.add(p.getName());
                    }
                }
                case "tp" -> {
                    if (sender instanceof Player p) {
                        for (PlacedCore c : coreService.getPlayerCores(p.getUniqueId())) {
                            candidates.add(c.getTerritoryName());
                        }
                    }
                }
                case "move" -> candidates.add("cancel");
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            candidates.add("supplement");
            for (CoreTier tier : configManager.getAllTiers()) {
                candidates.add(tier.id());
            }
        } else if (args.length == 4 && args[0].equalsIgnoreCase("give")) {
            candidates.addAll(List.of("1", "2", "5", "10"));
        }

        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return candidates.stream()
                .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }
}
