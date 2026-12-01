package dev.nerix.restartcm.bukkit;

import dev.nerix.restartcm.common.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Автономный отсчёт на самом бэкенде (когда velocity.enabled: false): боссбар, title и чат,
 * затем отключение игроков и перезагрузка. Только Bukkit API — работает и на Spigot.
 */
final class LocalRestart {

    private final RestartCMBukkit plugin;
    private final int total;
    private final String reason;
    private int remaining;
    private boolean firstTick = true;
    private boolean finished;
    private boolean titlesBroken;

    private BukkitTask task;
    private BossBar bar;
    private final Set<UUID> shown = new HashSet<>();

    LocalRestart(RestartCMBukkit plugin, int seconds, String reason) {
        this.plugin = plugin;
        this.total = Math.max(1, seconds);
        this.remaining = Math.max(0, seconds);
        this.reason = reason;
    }

    void start() {
        FileConfiguration config = plugin.getConfig();
        if (config.getBoolean("bossbar.enabled", true)) {
            bar = Bukkit.createBossBar("", parseColor(config.getString("bossbar.color", "RED")),
                    parseStyle(config.getString("bossbar.overlay", "PROGRESS")));
            bar.setProgress(1.0);
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 0L, 20L);
    }

    boolean isActive() {
        return !finished;
    }

    void cancel() {
        if (finished) {
            return;
        }
        finished = true;
        if (task != null) {
            task.cancel();
        }
        if (bar != null) {
            bar.removeAll();
        }
        String text = Colors.translate(plugin.getConfig().getString("chat.cancelled", ""));
        for (Player player : new ArrayList<Player>(Bukkit.getOnlinePlayers())) {
            try {
                player.resetTitle();
            } catch (Throwable ignored) {
                // title недоступен — не страшно
            }
            if (!text.isBlank()) {
                player.sendMessage(text);
            }
        }
        if (!text.isBlank()) {
            Bukkit.getConsoleSender().sendMessage(text);
        }
    }

    private void tick() {
        if (finished) {
            return;
        }
        FileConfiguration config = plugin.getConfig();
        syncViewers();

        if (remaining <= 0) {
            notifyPlayers(config, 0);
            finishNow();
            return;
        }
        if (bar != null) {
            bar.setTitle(Colors.translate(fill(config.getString("bossbar.text", ""), remaining)));
            bar.setProgress(Math.max(0.0, Math.min(1.0, (double) remaining / (double) total)));
        }
        notifyPlayers(config, remaining);
        remaining--;
    }

    private void finishNow() {
        finished = true;
        if (task != null) {
            task.cancel();
        }
        if (bar != null) {
            bar.removeAll();
        }
        plugin.restartNow(reason);
    }

    private void syncViewers() {
        if (bar == null) {
            return;
        }
        for (Player player : new ArrayList<Player>(Bukkit.getOnlinePlayers())) {
            if (shown.add(player.getUniqueId())) {
                bar.addPlayer(player);
            }
        }
    }

    private void notifyPlayers(FileConfiguration config, int secondsLeft) {
        boolean first = firstTick;
        firstTick = false;
        boolean zero = secondsLeft <= 0;
        int finalCountdown = config.getInt("title.final-countdown", 0);
        boolean finalPhase = zero || (finalCountdown > 0 && secondsLeft <= finalCountdown);
        List<Integer> titleAt = config.getIntegerList("title.show-at");
        List<Integer> chatAt = config.getIntegerList("chat.announce-at");
        boolean titleNow = config.getBoolean("title.enabled", true)
                && (first || titleAt.contains(secondsLeft) || (!zero && finalPhase));
        boolean chatNow = config.getBoolean("chat.enabled", true)
                && (first || chatAt.contains(secondsLeft));
        if (!titleNow && !chatNow) {
            return;
        }

        String chatText = Colors.translate(fill(config.getString("chat.text", ""), secondsLeft));
        String title = Colors.translate(fill(config.getString(finalPhase ? "title.final-title" : "title.title", ""), secondsLeft));
        String subtitle = Colors.translate(fill(config.getString(finalPhase ? "title.final-subtitle" : "title.subtitle", ""), secondsLeft));
        int fadeIn = finalPhase ? 0 : config.getInt("title.fade-in", 5);
        int stay = finalPhase ? 19 : config.getInt("title.stay", 50);
        int fadeOut = finalPhase ? 1 : config.getInt("title.fade-out", 10);

        for (Player player : new ArrayList<Player>(Bukkit.getOnlinePlayers())) {
            if (titleNow && !titlesBroken && !(title.isEmpty() && subtitle.isEmpty())) {
                try {
                    player.sendTitle(title, subtitle, fadeIn, stay, fadeOut);
                } catch (Throwable t) {
                    titlesBroken = true;
                    plugin.getLogger().warning("Title недоступен на этой версии сервера, отключаю: " + t);
                }
            }
            if (chatNow && !chatText.isBlank()) {
                player.sendMessage(chatText);
            }
        }
        if (chatNow && !chatText.isBlank()) {
            Bukkit.getConsoleSender().sendMessage(chatText);
        }
    }

    private String fill(String template, int secondsLeft) {
        return template
                .replace("{target}", plugin.displayName())
                .replace("{time}", TimeUtil.format(secondsLeft))
                .replace("{seconds}", String.valueOf(secondsLeft))
                .replace("{reason}", reason);
    }

    private static BarColor parseColor(String name) {
        try {
            return BarColor.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BarColor.RED;
        }
    }

    /** Те же слова, что на прокси: PROGRESS → SOLID, NOTCHED_N → SEGMENTED_N. */
    private static BarStyle parseStyle(String name) {
        String value = name.trim().toUpperCase(Locale.ROOT);
        if (value.equals("PROGRESS")) {
            value = "SOLID";
        } else if (value.startsWith("NOTCHED_")) {
            value = "SEGMENTED_" + value.substring("NOTCHED_".length());
        }
        try {
            return BarStyle.valueOf(value);
        } catch (IllegalArgumentException e) {
            return BarStyle.SOLID;
        }
    }
}
