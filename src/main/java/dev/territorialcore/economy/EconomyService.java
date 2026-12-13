package dev.territorialcore.economy;

import dev.territorialcore.config.ConfigManager;
import dev.territorialcore.config.CurrencyType;
import net.milkbowl.vault.economy.Economy;
import org.black_ixx.playerpoints.PlayerPoints;
import org.black_ixx.playerpoints.PlayerPointsAPI;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;

import java.text.DecimalFormat;
import java.util.logging.Logger;

/**
 * 多货币统一经济服务：支持 Vault 金币、PlayerPoints 点券、经验值、经验等级与免费模式。
 */
public final class EconomyService {

    private static final DecimalFormat MONEY_FORMAT = new DecimalFormat("#,##0.##");

    private final ConfigManager configManager;
    private final Logger logger;

    private Object vaultEconomy;
    private Object playerPointsApi;

    public EconomyService(@NotNull ConfigManager configManager, @NotNull Logger logger) {
        this.configManager = configManager;
        this.logger = logger;
        hookProviders();
    }

    public void hookProviders() {
        this.vaultEconomy = null;
        this.playerPointsApi = null;

        if (Bukkit.getPluginManager().isPluginEnabled("Vault")) {
            try {
                RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
                if (rsp != null) {
                    this.vaultEconomy = rsp.getProvider();
                    logger.info("已挂钩 Vault 经济系统: " + rsp.getProvider().getName());
                }
            } catch (Throwable t) {
                logger.warning("挂钩 Vault 失败: " + t.getMessage());
            }
        }

        if (Bukkit.getPluginManager().isPluginEnabled("PlayerPoints")) {
            try {
                PlayerPointsAPI api = PlayerPoints.getInstance().getAPI();
                if (api != null) {
                    this.playerPointsApi = api;
                    logger.info("已挂钩 PlayerPoints 点券系统。");
                }
            } catch (Throwable t) {
                logger.warning("挂钩 PlayerPoints 失败: " + t.getMessage());
            }
        }
    }

    public boolean isSupported(@NotNull CurrencyType type) {
        return switch (type) {
            case VAULT -> vaultEconomy != null;
            case PLAYER_POINTS -> playerPointsApi != null;
            case EXP_POINTS, EXP_LEVEL, FREE -> true;
        };
    }

    public double getBalance(@NotNull Player player, @NotNull CurrencyType type) {
        return switch (type) {
            case VAULT -> vaultEconomy != null ? ((Economy) vaultEconomy).getBalance(player) : 0.0;
            case PLAYER_POINTS -> playerPointsApi != null ? ((PlayerPointsAPI) playerPointsApi).look(player.getUniqueId()) : 0.0;
            case EXP_POINTS -> getTotalExperience(player);
            case EXP_LEVEL -> player.getLevel();
            case FREE -> Double.MAX_VALUE;
        };
    }

    public boolean has(@NotNull Player player, @NotNull CurrencyType type, double amount) {
        if (amount <= 0 || type == CurrencyType.FREE) {
            return true;
        }
        if (!isSupported(type)) {
            return false;
        }
        return getBalance(player, type) + 1e-6 >= amount;
    }

    public boolean withdraw(@NotNull Player player, @NotNull CurrencyType type, double amount) {
        if (amount <= 0 || type == CurrencyType.FREE) {
            return true;
        }
        if (!has(player, type, amount)) {
            return false;
        }
        return switch (type) {
            case VAULT -> ((Economy) vaultEconomy).withdrawPlayer(player, amount).transactionSuccess();
            case PLAYER_POINTS -> ((PlayerPointsAPI) playerPointsApi).take(player.getUniqueId(), (int) Math.ceil(amount));
            case EXP_POINTS -> {
                int current = getTotalExperience(player);
                int cost = (int) Math.ceil(amount);
                if (current < cost) yield false;
                setTotalExperience(player, current - cost);
                yield true;
            }
            case EXP_LEVEL -> {
                int cost = (int) Math.ceil(amount);
                if (player.getLevel() < cost) yield false;
                player.setLevel(player.getLevel() - cost);
                yield true;
            }
            case FREE -> true;
        };
    }

    public boolean deposit(@NotNull Player player, @NotNull CurrencyType type, double amount) {
        if (amount <= 0 || type == CurrencyType.FREE) {
            return true;
        }
        if (!isSupported(type)) {
            return false;
        }
        return switch (type) {
            case VAULT -> ((Economy) vaultEconomy).depositPlayer(player, amount).transactionSuccess();
            case PLAYER_POINTS -> ((PlayerPointsAPI) playerPointsApi).give(player.getUniqueId(), (int) Math.floor(amount));
            case EXP_POINTS -> {
                setTotalExperience(player, getTotalExperience(player) + (int) Math.floor(amount));
                yield true;
            }
            case EXP_LEVEL -> {
                player.setLevel(player.getLevel() + (int) Math.floor(amount));
                yield true;
            }
            case FREE -> true;
        };
    }

    @NotNull
    public String format(@NotNull CurrencyType type, double amount) {
        return formatPrice(type, amount);
    }

    /**
     * 格式化商品/升阶/扩展价格：当价格 <= 0 或货币为 FREE 时显示“免费”。
     */
    @NotNull
    public String formatPrice(@NotNull CurrencyType type, double amount) {
        if (type == CurrencyType.FREE || amount <= 0) {
            return configManager.getCurrencyDisplayName(CurrencyType.FREE);
        }
        return formatExactAmount(type, amount);
    }

    /**
     * 格式化玩家余额或数值：即使为 0 也真实显示 "0 金币" / "0 点券"，绝不误显示为“免费”。
     */
    @NotNull
    public String formatBalance(@NotNull CurrencyType type, double amount) {
        if (type == CurrencyType.FREE) {
            return configManager.getCurrencyDisplayName(CurrencyType.FREE);
        }
        return formatExactAmount(type, Math.max(0.0, amount));
    }

    @NotNull
    private String formatExactAmount(@NotNull CurrencyType type, double amount) {
        String num = switch (type) {
            case PLAYER_POINTS, EXP_POINTS, EXP_LEVEL -> String.valueOf((long) Math.ceil(amount));
            default -> MONEY_FORMAT.format(amount);
        };
        return num + " " + configManager.getCurrencyDisplayName(type);
    }

    // ---- 精确原版经验值换算工具 ----

    public static int getTotalExperience(@NotNull Player player) {
        int level = player.getLevel();
        int expAtLevel = getExpAtLevel(level);
        int expToNext = getExpToNextLevel(level);
        return expAtLevel + Math.round(expToNext * player.getExp());
    }

    public static void setTotalExperience(@NotNull Player player, int totalExp) {
        int clamped = Math.max(0, totalExp);
        player.setExp(0.0f);
        player.setLevel(0);
        player.setTotalExperience(0);

        int level = 0;
        int remaining = clamped;
        while (true) {
            int toNext = getExpToNextLevel(level);
            if (remaining < toNext) {
                break;
            }
            remaining -= toNext;
            level++;
        }
        player.setLevel(level);
        int toNext = getExpToNextLevel(level);
        player.setExp(toNext > 0 ? Math.min(0.9999f, (float) remaining / toNext) : 0.0f);
        player.setTotalExperience(clamped);
    }

    public static int getExpToNextLevel(int level) {
        if (level <= 15) {
            return 2 * level + 7;
        }
        if (level <= 30) {
            return 5 * level - 38;
        }
        return 9 * level - 158;
    }

    public static int getExpAtLevel(int level) {
        if (level <= 16) {
            return level * level + 6 * level;
        }
        if (level <= 31) {
            return (int) Math.round(2.5 * level * level - 40.5 * level + 360);
        }
        return (int) Math.round(4.5 * level * level - 162.5 * level + 2220);
    }
}
