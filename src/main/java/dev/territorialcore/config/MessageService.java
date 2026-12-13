package dev.territorialcore.config;

import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一消息渲染与发送服务：
 * - 同时支持 MiniMessage 标签与传统 & / &#RRGGBB / &x&R&R&G&G&B&B 色码
 * - 自动软兼容 PlaceholderAPI
 */
public final class MessageService {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY_AMPERSAND = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();
    private static final LegacyComponentSerializer LEGACY_SECTION = LegacyComponentSerializer.builder()
            .character('§')
            .hexColors()
            .build();

    private static final Pattern HEX_PATTERN = Pattern.compile("&#([0-9a-fA-F]{6})");
    private static final Pattern LEGACY_CODE_PATTERN = Pattern.compile("&([0-9a-fA-Fk-oK-OrR])");

    private final ConfigManager configManager;

    public MessageService(@NotNull ConfigManager configManager) {
        this.configManager = configManager;
    }

    public boolean isPapiAvailable() {
        return Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
    }

    @NotNull
    public String applyPlaceholders(@Nullable OfflinePlayer player, @NotNull String text, @Nullable Map<String, String> placeholders) {
        String result = text.replace("%prefix%", configManager.getPrefix());
        if (placeholders != null && !placeholders.isEmpty()) {
            for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                result = result.replace(entry.getKey(), entry.getValue() != null ? entry.getValue() : "");
            }
        }
        if (player != null && isPapiAvailable()) {
            try {
                result = PlaceholderAPI.setPlaceholders(player, result);
            } catch (Throwable ignored) {
                // 避免第三方 PAPI 扩展抛异常中断主流程
            }
        }
        return result;
    }

    /**
     * 将同时包含 MiniMessage 标签和传统 & / &#RRGGBB 色码的字符串转为 Adventure Component。
     */
    @NotNull
    public Component parse(@Nullable OfflinePlayer player, @NotNull String raw, @Nullable Map<String, String> placeholders) {
        String text = applyPlaceholders(player, raw, placeholders);
        String normalized = convertLegacyToMiniMessage(text);
        try {
            return MINI_MESSAGE.deserialize(normalized).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
        } catch (Exception ex) {
            return LEGACY_AMPERSAND.deserialize(text).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
        }
    }

    @NotNull
    public Component parse(@NotNull String raw) {
        return parse(null, raw, Collections.emptyMap());
    }

    @NotNull
    public List<Component> parseList(@Nullable OfflinePlayer player, @NotNull List<String> lines, @Nullable Map<String, String> placeholders) {
        List<Component> result = new ArrayList<>(lines.size());
        for (String line : lines) {
            result.add(parse(player, line, placeholders));
        }
        return result;
    }

    /**
     * 转为带 § 色码的旧版字符串（供 DecentHolograms 等基于 Legacy 字符串的插件使用）。
     */
    @NotNull
    public String toLegacySection(@Nullable OfflinePlayer player, @NotNull String raw, @Nullable Map<String, String> placeholders) {
        Component component = parse(player, raw, placeholders);
        return LEGACY_SECTION.serialize(component);
    }

    public void send(@NotNull CommandSender sender, @NotNull String messageKey) {
        send(sender, messageKey, Collections.emptyMap());
    }

    public void send(@NotNull CommandSender sender, @NotNull String messageKey, @NotNull Map<String, String> placeholders) {
        String raw = configManager.getMessage(messageKey);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        OfflinePlayer player = sender instanceof Player p ? p : null;
        sender.sendMessage(parse(player, raw, placeholders));
    }

    public void sendRaw(@NotNull CommandSender sender, @NotNull String raw, @Nullable Map<String, String> placeholders) {
        if (raw.isEmpty()) {
            return;
        }
        OfflinePlayer player = sender instanceof Player p ? p : null;
        sender.sendMessage(parse(player, raw, placeholders));
    }

    /**
     * 将传统 & 色码和 &#RRGGBB 转换为等价的 MiniMessage 标签，使得两者可以自由混写。
     */
    @NotNull
    public static String convertLegacyToMiniMessage(@NotNull String input) {
        if (input.indexOf('&') == -1 && input.indexOf('§') == -1) {
            return input;
        }
        String text = input.replace('§', '&');
        Matcher hexMatcher = HEX_PATTERN.matcher(text);
        StringBuffer hexSb = new StringBuffer();
        while (hexMatcher.find()) {
            hexMatcher.appendReplacement(hexSb, "<#" + hexMatcher.group(1) + ">");
        }
        hexMatcher.appendTail(hexSb);

        Matcher codeMatcher = LEGACY_CODE_PATTERN.matcher(hexSb.toString());
        StringBuffer out = new StringBuffer();
        while (codeMatcher.find()) {
            char code = Character.toLowerCase(codeMatcher.group(1).charAt(0));
            String replacement = switch (code) {
                case '0' -> "<black>";
                case '1' -> "<dark_blue>";
                case '2' -> "<dark_green>";
                case '3' -> "<dark_aqua>";
                case '4' -> "<dark_red>";
                case '5' -> "<dark_purple>";
                case '6' -> "<gold>";
                case '7' -> "<gray>";
                case '8' -> "<dark_gray>";
                case '9' -> "<blue>";
                case 'a' -> "<green>";
                case 'b' -> "<aqua>";
                case 'c' -> "<red>";
                case 'd' -> "<light_purple>";
                case 'e' -> "<yellow>";
                case 'f' -> "<white>";
                case 'k' -> "<obfuscated>";
                case 'l' -> "<bold>";
                case 'm' -> "<strikethrough>";
                case 'n' -> "<underlined>";
                case 'o' -> "<italic>";
                case 'r' -> "<reset>";
                default -> "&" + code;
            };
            codeMatcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        codeMatcher.appendTail(out);
        return out.toString();
    }
}
