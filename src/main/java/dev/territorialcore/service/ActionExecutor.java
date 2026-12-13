package dev.territorialcore.service;

import dev.territorialcore.config.MessageService;
import dev.territorialcore.scheduler.PlatformScheduler;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 动作脚本执行器，支持以下前缀：
 * [tell] / [message] / [title] / [actionbar] / [sound] / [command] / [console]
 */
public final class ActionExecutor {

    private final MessageService messageService;
    private final PlatformScheduler scheduler;

    public ActionExecutor(@NotNull MessageService messageService, @NotNull PlatformScheduler scheduler) {
        this.messageService = messageService;
        this.scheduler = scheduler;
    }

    public void execute(@NotNull Player player, @NotNull List<String> actions, @NotNull Map<String, String> placeholders) {
        if (actions.isEmpty()) {
            return;
        }
        for (String raw : actions) {
            if (raw == null || raw.isBlank()) continue;
            String line = raw.trim();
            String lower = line.toLowerCase(Locale.ROOT);

            if (lower.startsWith("[tell]")) {
                String content = line.substring(6).trim();
                messageService.sendRaw(player, content, placeholders);
            } else if (lower.startsWith("[message]")) {
                String content = line.substring(9).trim();
                messageService.sendRaw(player, content, placeholders);
            } else if (lower.startsWith("[actionbar]")) {
                String content = line.substring(11).trim();
                Component comp = messageService.parse(player, content, placeholders);
                scheduler.runAtEntity(player, () -> player.sendActionBar(comp));
            } else if (lower.startsWith("[title]")) {
                String content = line.substring(7).trim();
                String[] parts = content.split(";", 2);
                Component mainTitle = messageService.parse(player, parts[0].trim(), placeholders);
                Component subTitle = parts.length > 1
                        ? messageService.parse(player, parts[1].trim(), placeholders)
                        : Component.empty();
                Title title = Title.title(
                        mainTitle,
                        subTitle,
                        Title.Times.times(Duration.ofMillis(300), Duration.ofMillis(2500), Duration.ofMillis(500))
                );
                scheduler.runAtEntity(player, () -> player.showTitle(title));
            } else if (lower.startsWith("[sound]")) {
                String content = line.substring(7).trim();
                playSound(player, content);
            } else if (lower.startsWith("[command]")) {
                String cmd = messageService.applyPlaceholders(player, line.substring(9).trim(), placeholders);
                if (cmd.startsWith("/")) cmd = cmd.substring(1);
                final String finalCmd = cmd;
                scheduler.runAtEntity(player, () -> player.performCommand(finalCmd));
            } else if (lower.startsWith("[console]")) {
                String cmd = messageService.applyPlaceholders(player, line.substring(9).trim(), placeholders);
                if (cmd.startsWith("/")) cmd = cmd.substring(1);
                final String finalCmd = cmd;
                scheduler.runGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), finalCmd));
            } else {
                messageService.sendRaw(player, line, placeholders);
            }
        }
    }

    private void playSound(@NotNull Player player, @NotNull String spec) {
        String[] parts = spec.split("[:;,]");
        String soundName = parts[0].trim();
        float volume = parts.length > 1 ? parseFloat(parts[1], 1.0f) : 1.0f;
        float pitch = parts.length > 2 ? parseFloat(parts[2], 1.0f) : 1.0f;

        Sound sound = resolveSound(soundName);
        if (sound != null) {
            scheduler.runAtEntity(player, () -> player.playSound(player.getLocation(), sound, volume, pitch));
        }
    }

    private Sound resolveSound(@NotNull String raw) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '.');
        NamespacedKey key = NamespacedKey.minecraft(normalized);
        Sound byKey = Registry.SOUNDS.get(key);
        if (byKey != null) {
            return byKey;
        }
        String rawLower = raw.trim().toLowerCase(Locale.ROOT);
        for (Sound s : Registry.SOUNDS) {
            NamespacedKey k = Registry.SOUNDS.getKey(s);
            if (k != null && (k.getKey().equals(rawLower) || k.getKey().replace('.', '_').equals(rawLower))) {
                return s;
            }
        }
        return null;
    }

    private float parseFloat(@NotNull String raw, float fallback) {
        try {
            return Float.parseFloat(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
