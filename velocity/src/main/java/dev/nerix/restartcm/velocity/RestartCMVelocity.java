package dev.nerix.restartcm.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

import dev.nerix.restartcm.common.ConnectionType;

import java.io.IOException;
import java.nio.file.Path;

/**
 * RestartCM — Velocity-часть. Координирует перезагрузку серверов сети:
 * показывает игрокам боссбар/title/чат с обратным отсчётом и в нужный момент
 * даёт команду бэкендам (у которых установлен RestartCM) или выключает сам прокси.
 */
@Plugin(
        id = "restartcm",
        name = "RestartCM",
        version = "1.1",
        description = "Перезагрузка серверов сети с обратным отсчётом и оповещением игроков",
        authors = {"_Nerix"}
)
public final class RestartCMVelocity {

    private final ProxyServer proxy;
    private final Logger logger;
    private Path dataDirectory;

    private volatile VelocityConfig config;
    private volatile BackendTransport link = BackendTransport.NONE;
    private RestartManager manager;

    @Inject
    public RestartCMVelocity(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        // Папка plugins/RestartCM (Velocity сам дал бы plugins/restartcm)
        dataDirectory = DataFolder.resolve(dataDirectory, logger);

        try {
            config = VelocityConfig.load(dataDirectory);
        } catch (IOException | RuntimeException e) {
            logger.error("Не удалось загрузить config.yml, плагин отключён", e);
            return;
        }

        manager = new RestartManager(this);
        startLink();

        CommandManager commands = proxy.getCommandManager();
        CommandMeta meta = commands.metaBuilder("restart")
                .aliases("restarting", "перезагрузка")
                .plugin(this)
                .build();
        commands.register(meta, new RestartCommand(this));

        logger.info("RestartCM 1.1 запущен. Команды: /restart, /restarting, /перезагрузка");
    }

    /** Выбирает способ связи по network.type и запускает его. */
    private void startLink() {
        ConnectionType type = config.connectionType();
        if (type == null) {
            logger.error("Неизвестный network.type '{}'. Допустимо: PORT, MYSQL, MARIADB, POSTGRESQL. "
                    + "Перезагрузка бэкендов недоступна, перезагрузка самого прокси работает.", config.connectionTypeRaw());
            return;
        }
        BackendTransport candidate = type == ConnectionType.PORT
                ? new BackendHub(this)
                : new DbTransport(this, config.dbSettings(type));
        try {
            candidate.start();
            link = candidate;
        } catch (IOException | RuntimeException e) {
            logger.error("Не удалось запустить связь с бэкендами ({}): {}. Перезагрузка бэкендов недоступна, "
                    + "перезагрузка самого прокси работает.", type, e.getMessage());
            candidate.stop();
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (manager != null) {
            manager.shutdown();
        }
        link.stop();
    }

    // ------------------------------------------------------------------ доступ для остальных классов

    ProxyServer proxy() {
        return proxy;
    }

    Logger logger() {
        return logger;
    }

    VelocityConfig config() {
        return config;
    }

    BackendTransport link() {
        return link;
    }

    RestartManager manager() {
        return manager;
    }

    void reloadConfig() throws IOException {
        this.config = VelocityConfig.load(dataDirectory);
    }

    /** Сообщение из секции messages: с префиксом. */
    void say(CommandSource to, String key, String... keyValue) {
        VelocityConfig current = config;
        to.sendMessage(Text.color(current.message("prefix") + Text.fill(current.message(key), keyValue)));
    }

    /** Многострочное сообщение из секции messages: без префикса. */
    void sayLines(CommandSource to, String key, String... keyValue) {
        for (String line : config.messageLines(key)) {
            to.sendMessage(Text.color(Text.fill(line, keyValue)));
        }
    }
}
