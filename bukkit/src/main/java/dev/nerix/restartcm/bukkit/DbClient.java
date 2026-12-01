package dev.nerix.restartcm.bukkit;

import dev.nerix.restartcm.common.DbBus;
import dev.nerix.restartcm.common.DbSettings;
import dev.nerix.restartcm.common.Protocol;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Связь с Velocity через общую базу данных: раз в несколько секунд сообщает «я жив» (строка в таблице servers),
 * а каждую секунду-две проверяет, нет ли для этого сервера подписанной команды перезагрузки.
 */
final class DbClient implements LinkClient, Runnable {

    private final RestartCMBukkit plugin;
    private final String serverName;
    private final String serverKey;
    private final String display;
    private final String platform;
    private final String version;
    private final String secret;
    private final DbSettings settings;
    private final int reconnectSeconds;
    private final DbBus bus;

    /** Недавно выполненные команды — защита от повторного выполнения одной и той же записи. */
    private final Set<String> handled = new LinkedHashSet<>();

    private volatile boolean running;
    private volatile boolean connected;
    private boolean failureLogged;
    private Thread thread;

    DbClient(RestartCMBukkit plugin, String serverName, String display, String platform, String version,
             String secret, DbSettings settings, int reconnectSeconds) {
        this.plugin = plugin;
        this.serverName = serverName;
        this.serverKey = serverName.toLowerCase(Locale.ROOT);
        this.display = display;
        this.platform = platform;
        this.version = version;
        this.secret = secret;
        this.settings = settings;
        this.reconnectSeconds = Math.max(1, reconnectSeconds);
        this.bus = new DbBus(settings);
    }

    @Override
    public void start() {
        String error = settings.validate();
        if (error != null) {
            plugin.getLogger().warning("Настройки базы данных: " + error + ". Связь с прокси не запущена.");
            return;
        }
        running = true;
        thread = new Thread(this, "RestartCM-db-link");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000);   // дождёмся, пока поток уберёт нашу строку из базы
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public String describe() {
        return settings.type() + " " + settings.host() + ":" + settings.port() + "/" + settings.database();
    }

    @Override
    public void run() {
        long lastBeat = 0;
        long pollMs = Math.max(250, settings.pollIntervalMs());
        long beatMs = Math.max(1, settings.heartbeatSeconds()) * 1000L;
        try {
            while (running) {
                try {
                    bus.ensureConnected();
                    long now = System.currentTimeMillis();

                    if (!connected) {
                        // Новое подключение: забываем старые команды и объявляем о себе
                        bus.dropCommandsFor(serverKey);
                        bus.heartbeat(serverKey, serverName, display, platform, version);
                        lastBeat = now;
                        connected = true;
                        failureLogged = false;
                        plugin.getLogger().info("Подключено к базе данных " + describe() + " как '" + serverName + "'");
                    } else if (now - lastBeat >= beatMs) {
                        bus.heartbeat(serverKey, serverName, display, platform, version);
                        lastBeat = now;
                    }

                    handleCommands();
                    Thread.sleep(pollMs);
                } catch (SQLException | RuntimeException e) {
                    boolean wasConnected = connected;
                    connected = false;
                    bus.close();
                    if (wasConnected) {
                        plugin.getLogger().warning("Связь с базой данных потеряна (" + e.getMessage()
                                + "). Переподключение каждые " + reconnectSeconds + " с.");
                        failureLogged = true;
                    } else if (!failureLogged) {
                        plugin.getLogger().warning("Не удалось подключиться к базе данных " + describe() + ": "
                                + e.getMessage() + ". Буду пробовать каждые " + reconnectSeconds
                                + " с (повторно в лог не пишу).");
                        failureLogged = true;
                    }
                    Thread.sleep(reconnectSeconds * 1000L);
                }
            }
        } catch (InterruptedException ignored) {
            // нас остановили
        } finally {
            connected = false;
            try {
                bus.removeServer(serverKey);   // чтобы прокси сразу увидел, что плагина больше нет
            } catch (SQLException | RuntimeException ignored) {
                // база недоступна — прокси сам заметит по счётчику
            }
            bus.close();
        }
    }

    private void handleCommands() throws SQLException {
        List<DbBus.Command> commands = new ArrayList<>(bus.pollCommands(serverKey));
        for (DbBus.Command command : commands) {
            if (!bus.claim(command.id())) {
                continue;   // команду уже забрал другой экземпляр
            }
            String expected = Protocol.commandProof(secret, command.id(), serverKey, command.reason());
            if (!Protocol.matches(expected, command.sig())) {
                plugin.getLogger().warning("Команда " + command.id() + " отклонена: неверная подпись (проверьте секрет).");
                continue;
            }
            if (!handled.add(command.id())) {
                continue;
            }
            if (handled.size() > 100) {
                handled.remove(handled.iterator().next());
            }
            plugin.handleRestartRequest(command.reason());
        }
    }
}
