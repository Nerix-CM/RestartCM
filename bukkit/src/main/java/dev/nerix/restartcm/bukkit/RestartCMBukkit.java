package dev.nerix.restartcm.bukkit;

import dev.nerix.restartcm.common.ConnectionType;
import dev.nerix.restartcm.common.DbSettings;
import dev.nerix.restartcm.common.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

/**
 * RestartCM — бэкенд-часть (Spigot/Paper/Bukkit 1.21+).
 *
 * <p>Два режима (velocity.enabled в config.yml):
 * <ul>
 *   <li><b>за Velocity</b> — подключается к прокси (по порту или через БД) и по его команде перезагружает сервер;
 *       отсчёт и оповещения показывает прокси;</li>
 *   <li><b>автономно</b> — команда /restart работает прямо здесь, со своим боссбаром, title и чатом.</li>
 * </ul>
 * Используется только Bukkit API (без Adventure) — один и тот же код работает на 1.21.x и 26.x.
 */
public final class RestartCMBukkit extends JavaPlugin implements CommandExecutor, TabCompleter {

    private static final String PLACEHOLDER = "CHANGE_ME";
    private static final List<String> TIME_HINTS = List.of("10s", "30s", "1m", "2m", "5m", "10m");

    private LinkClient link;
    private LocalRestart local;
    private RestartCommandRewriter rewriter;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (getConfig().contains("proxy.secret") && !getConfig().contains("velocity.secret")) {
            getLogger().warning("config.yml в старом формате (RestartCM 1.0). Удалите его и перезапустите сервер — "
                    + "создастся новый (формат 1.1: velocity.*, display-name, автономный режим).");
        }

        for (String name : List.of("restart", "restartcm")) {
            PluginCommand command = getCommand(name);
            if (command != null) {
                command.setExecutor(this);
                command.setTabCompleter(this);
            }
        }
        applyMode();
    }

    @Override
    public void onDisable() {
        stopEverything();
    }

    private boolean velocityEnabled() {
        return getConfig().getBoolean("velocity.enabled", true);
    }

    /** Русское название сервера для {target}. */
    String displayName() {
        String display = getConfig().getString("display-name", "").trim();
        if (!display.isEmpty()) {
            return display;
        }
        String name = getConfig().getString("server-name", "").trim();
        return name.isEmpty() || name.equalsIgnoreCase(PLACEHOLDER) ? "сервер" : name;
    }

    // ------------------------------------------------------------------ режимы

    private void applyMode() {
        stopEverything();
        if (velocityEnabled()) {
            startLink();
        } else {
            rewriter = new RestartCommandRewriter();
            try {
                Bukkit.getPluginManager().registerEvents(rewriter, this);
            } catch (RuntimeException e) {
                getLogger().warning("Не удалось перехватить встроенную /restart (" + e.getMessage()
                        + "). Используйте /restarting или /перезагрузка.");
            }
            getLogger().info("Автономный режим (velocity.enabled: false): /restart, /restarting, /перезагрузка "
                    + "работают на этом сервере. Связь с Velocity отключена.");
        }
    }

    private void stopEverything() {
        if (link != null) {
            link.stop();
            link = null;
        }
        if (local != null) {
            local.cancel();
            local = null;
        }
        if (rewriter != null) {
            try {
                HandlerList.unregisterAll(rewriter);
            } catch (RuntimeException ignored) {
                // сервер уже выключается
            }
            rewriter = null;
        }
    }

    private void startLink() {
        FileConfiguration config = getConfig();
        String serverName = config.getString("server-name", "").trim();
        String secret = config.getString("velocity.secret", "").trim();

        ConnectionType type = ConnectionType.parse(config.getString("velocity.connection-type", "PORT"));
        if (type == null) {
            getLogger().warning("Неизвестный velocity.connection-type '" + config.getString("velocity.connection-type")
                    + "'. Допустимо: PORT, MYSQL, MARIADB, POSTGRESQL.");
            return;
        }
        if (serverName.isEmpty() || serverName.equalsIgnoreCase(PLACEHOLDER)) {
            getLogger().warning("Не задан server-name в config.yml — укажите имя этого сервера из velocity.toml. "
                    + "Пока не задано, прокси не сможет перезагрузить этот сервер. "
                    + "(Если сервер работает без Velocity — поставьте velocity.enabled: false.)");
            return;
        }
        if (secret.isEmpty() || secret.equals(PLACEHOLDER)) {
            getLogger().warning("Не задан velocity.secret в config.yml — скопируйте network.secret из конфига прокси.");
            return;
        }

        String platform = Bukkit.getName() + " " + Bukkit.getBukkitVersion();
        String version = pluginVersion();
        String display = displayName();

        if (type == ConnectionType.PORT) {
            link = new ProxyClient(this, serverName,
                    config.getString("velocity.socket.host", "127.0.0.1").trim(),
                    config.getInt("velocity.socket.port", 25599),
                    secret,
                    config.getInt("velocity.socket.reconnect-seconds", 5),
                    platform, version, display);
        } else {
            DbSettings settings = new DbSettings(
                    type,
                    config.getString("velocity.database.host", "127.0.0.1").trim(),
                    config.getInt("velocity.database.port", 3306),
                    config.getString("velocity.database.name", "restartcm").trim(),
                    config.getString("velocity.database.user", "restartcm"),
                    config.getString("velocity.database.password", ""),
                    config.getString("velocity.database.table-prefix", "restartcm_").trim(),
                    config.getString("velocity.database.params", ""),
                    config.getInt("velocity.database.poll-interval-ms", 1000),
                    config.getInt("velocity.database.heartbeat-seconds", 5),
                    20);
            link = new DbClient(this, serverName, display, platform, version, secret, settings,
                    config.getInt("velocity.database.reconnect-seconds", 5));
        }
        link.start();
    }

    private String pluginVersion() {
        try {
            return getDescription().getVersion();
        } catch (Throwable t) {
            return "1.1";
        }
    }

    // ------------------------------------------------------------------ перезагрузка

    /** Команда от прокси (вызывается из потока связи). */
    void handleRestartRequest(String reason) {
        getLogger().warning("Получена команда перезагрузки от прокси. Причина: " + reason);
        try {
            Bukkit.getScheduler().runTask(this, () -> restartNow(reason));
        } catch (RuntimeException e) {
            getLogger().warning("Не удалось запланировать перезагрузку: " + e.getMessage());
        }
    }

    /** Главный поток: сначала отключаем игроков (Velocity отправит их на запасной сервер), затем перезагружаем. */
    void restartNow(String reason) {
        String message = Colors.translate(getConfig().getString("restart.kick-message", "&cСервер перезагружается")
                .replace("{reason}", reason));

        for (Player player : new ArrayList<Player>(Bukkit.getOnlinePlayers())) {
            try {
                player.kickPlayer(message);
            } catch (Throwable ignored) {
                // если метод недоступен — игроков отключит сама перезагрузка
            }
        }

        long delay = Math.max(0L, getConfig().getLong("restart.delay-ticks", 20L));
        try {
            Bukkit.getScheduler().runTaskLater(this, this::performRestart, delay);
        } catch (RuntimeException e) {
            performRestart();
        }
    }

    private void performRestart() {
        String method = getConfig().getString("restart.method", "SPIGOT").trim().toUpperCase(Locale.ROOT);
        if (method.equals("SPIGOT")) {
            try {
                Bukkit.spigot().restart();
                return;
            } catch (Throwable t) {
                getLogger().warning("Bukkit.spigot().restart() недоступен (" + t + "), использую обычную остановку.");
            }
        }
        Bukkit.shutdown();
    }

    // ------------------------------------------------------------------ команды

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("restartcm")) {
            infoCommand(sender, label, args);
        } else {
            restartCommand(sender, args);
        }
        return true;
    }

    /** /restartcm [status|reload] */
    private void infoCommand(CommandSender sender, String label, String[] args) {
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> {
                sender.sendMessage(Colors.translate("&8[&cRestartCM&8] &7Сервер: &f"
                        + getConfig().getString("server-name", PLACEHOLDER) + " &8(&f" + displayName() + "&8)"));
                if (!velocityEnabled()) {
                    sender.sendMessage(Colors.translate("&8[&cRestartCM&8] &7Режим: &eавтономный &7(Velocity отключён)"));
                } else if (link == null) {
                    sender.sendMessage(Colors.translate("&8[&cRestartCM&8] &7Связь с Velocity: &cне запущена &7(см. консоль и config.yml)"));
                } else {
                    sender.sendMessage(Colors.translate("&8[&cRestartCM&8] &7Связь &f" + link.describe() + "&7: "
                            + (link.isConnected() ? "&aподключено" : "&cнет соединения")));
                }
            }
            case "reload" -> {
                reloadConfig();
                applyMode();
                msg(sender, "reload-done");
            }
            default -> sender.sendMessage(Colors.translate("&8[&cRestartCM&8] &7Использование: &f/" + label + " [status|reload]"));
        }
    }

    /** /restart [время] [причина] | cancel — только в автономном режиме. */
    private void restartCommand(CommandSender sender, String[] args) {
        FileConfiguration config = getConfig();
        if (velocityEnabled()) {
            msg(sender, "velocity-managed");
            return;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            for (String line : config.getStringList("messages.usage")) {
                sender.sendMessage(Colors.translate(line.replace("{default}",
                        TimeUtil.format(config.getInt("restart.default-time", 60)))));
            }
            return;
        }

        String first = args[0].toLowerCase(Locale.ROOT);
        if (first.equals("cancel") || first.equals("отмена")) {
            if (local != null && local.isActive()) {
                local.cancel();
                local = null;
                msg(sender, "cancel-done");
            } else {
                msg(sender, "cancel-none");
            }
            return;
        }

        if (local != null && local.isActive()) {
            msg(sender, "already-running");
            return;
        }

        int seconds = Math.max(0, config.getInt("restart.default-time", 60));
        int reasonFrom = 0;
        OptionalInt parsed = TimeUtil.parse(args[0]);
        if (parsed.isPresent()) {
            seconds = parsed.getAsInt();
            reasonFrom = 1;
        }
        int max = Math.max(1, config.getInt("restart.max-time", 3600));
        if (seconds > max) {
            msg(sender, "time-too-long", "{max}", TimeUtil.format(max));
            return;
        }
        String reason = reasonFrom < args.length
                ? String.join(" ", Arrays.copyOfRange(args, reasonFrom, args.length))
                : config.getString("restart.default-reason", "");
        if (reason.length() > 200) {
            reason = reason.substring(0, 200);
        }

        local = new LocalRestart(this, seconds, reason);
        local.start();
        msg(sender, "started", "{time}", TimeUtil.format(seconds), "{reason}", reason);
    }

    private void msg(CommandSender to, String key, String... keyValue) {
        FileConfiguration config = getConfig();
        String text = config.getString("messages." + key, key);
        for (int i = 0; i + 1 < keyValue.length; i += 2) {
            text = text.replace(keyValue[i], keyValue[i + 1]);
        }
        to.sendMessage(Colors.translate(config.getString("messages.prefix", "") + text));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length != 1) {
            return out;
        }
        String typed = args[0].toLowerCase(Locale.ROOT);
        List<String> options = command.getName().equalsIgnoreCase("restartcm")
                ? List.of("status", "reload")
                : velocityEnabled() ? List.of() : concat(List.of("cancel"), TIME_HINTS);
        for (String option : options) {
            if (option.startsWith(typed)) {
                out.add(option);
            }
        }
        return out;
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }
}
