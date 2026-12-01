package dev.nerix.restartcm.velocity;

import dev.nerix.restartcm.common.DbBus;
import dev.nerix.restartcm.common.DbSettings;
import dev.nerix.restartcm.common.Protocol;
import org.slf4j.Logger;

import java.io.IOException;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Связь с бэкендами через общую базу данных.
 * Присутствие плагина определяется по счётчику «beat», который бэкенд регулярно увеличивает.
 */
final class DbTransport implements BackendTransport {

    /** Команда, которую никто не забрал за это время, удаляется. */
    private static final long COMMAND_TTL_MS = 60_000L;

    private record Seen(BackendInfo info, long beat, long changedAtMs) {
    }

    private final Logger logger;
    private final DbSettings settings;
    private final String secret;
    private final DbBus bus;
    private final Map<String, Seen> seen = new ConcurrentHashMap<>();
    private final Set<String> online = new HashSet<>();

    private ScheduledExecutorService executor;
    private volatile boolean errorLogged;
    private int pollCounter;

    DbTransport(RestartCMVelocity plugin, DbSettings settings) {
        this.logger = plugin.logger();
        this.settings = settings;
        this.secret = plugin.config().secret();
        this.bus = new DbBus(settings);
    }

    @Override
    public void start() throws IOException {
        String error = settings.validate();
        if (error != null) {
            throw new IOException("настройки базы данных: " + error);
        }
        if (secret.isEmpty() || secret.equals("%SECRET%")) {
            throw new IOException("network.secret не задан в config.yml");
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "RestartCM-db");
            thread.setDaemon(true);
            return thread;
        });
        long interval = Math.max(250, settings.pollIntervalMs());
        executor.scheduleWithFixedDelay(this::poll, 0, interval, TimeUnit.MILLISECONDS);
        logger.info("Связь через базу данных: {}", describe());
    }

    @Override
    public void stop() {
        if (executor != null) {
            executor.shutdownNow();
        }
        bus.close();
    }

    @Override
    public String describe() {
        return settings.type() + " " + settings.host() + ":" + settings.port() + "/" + settings.database();
    }

    @Override
    public Optional<BackendInfo> find(String serverName) {
        Seen entry = seen.get(key(serverName));
        if (entry != null && fresh(entry, System.currentTimeMillis())) {
            return Optional.of(entry.info());
        }
        return Optional.empty();
    }

    @Override
    public boolean sendRestart(String serverName, String reason) {
        String serverKey = key(serverName);
        String clean = reason == null ? "" : (reason.length() > 500 ? reason.substring(0, 500) : reason);
        String id = UUID.randomUUID().toString();
        String sig = Protocol.commandProof(secret, id, serverKey, clean);
        try {
            bus.insertCommand(id, serverKey, clean, sig, System.currentTimeMillis());
            return true;
        } catch (SQLException e) {
            logger.error("Не удалось записать команду для '{}' в базу: {}", serverName, e.getMessage());
            bus.close();
            return false;
        }
    }

    // ------------------------------------------------------------------ опрос

    private void poll() {
        try {
            long now = System.currentTimeMillis();
            List<DbBus.ServerRow> rows = bus.readServers();

            Set<String> present = new HashSet<>();
            for (DbBus.ServerRow row : rows) {
                present.add(row.key());
                BackendInfo info = new BackendInfo(row.name(),
                        row.display().isBlank() ? row.name() : row.display(), row.platform(), row.version());
                Seen old = seen.get(row.key());
                long changedAt;
                if (old == null) {
                    changedAt = 0;                       // впервые видим строку: сигнал ещё не подтверждён
                } else if (old.beat() != row.beat()) {
                    changedAt = now;                     // счётчик изменился — бэкенд жив
                } else {
                    changedAt = old.changedAtMs();
                }
                seen.put(row.key(), new Seen(info, row.beat(), changedAt));
            }
            seen.keySet().retainAll(present);

            updateOnlineLog(now);

            if (++pollCounter % 10 == 0) {
                bus.deleteExpiredCommands(now - COMMAND_TTL_MS);
            }
            if (errorLogged) {
                errorLogged = false;
                logger.info("Связь с базой данных восстановлена");
            }
        } catch (SQLException | RuntimeException e) {
            if (!errorLogged) {
                errorLogged = true;
                logger.error("Нет связи с базой данных ({}). Буду пробовать снова, повторно в лог не пишу.", e.getMessage());
            }
            bus.close();
        }
    }

    private void updateOnlineLog(long now) {
        Set<String> nowOnline = new HashSet<>();
        for (Map.Entry<String, Seen> entry : seen.entrySet()) {
            if (fresh(entry.getValue(), now)) {
                nowOnline.add(entry.getKey());
                if (!online.contains(entry.getKey())) {
                    BackendInfo info = entry.getValue().info();
                    logger.info("Бэкенд '{}' ({}) на связи: {}, RestartCM {}",
                            info.name(), info.display(), info.platform(), info.version());
                }
            }
        }
        for (String key : online) {
            if (!nowOnline.contains(key)) {
                logger.info("Бэкенд '{}' больше не на связи", key);
            }
        }
        online.clear();
        online.addAll(nowOnline);
    }

    private boolean fresh(Seen entry, long now) {
        return entry.changedAtMs() > 0 && now - entry.changedAtMs() <= settings.offlineAfterSeconds() * 1000L;
    }

    private static String key(String serverName) {
        return serverName.toLowerCase(Locale.ROOT);
    }
}
