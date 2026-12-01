package dev.nerix.restartcm.common;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Обмен через общую базу данных. Таблицы создаются автоматически.
 *
 * <p>{@code <prefix>servers}  — строка на каждый бэкенд: имя, русское название, платформа, версия и счётчик
 * {@code beat}, который бэкенд увеличивает каждые несколько секунд («я жив»). Прокси не сравнивает время
 * (часы машин могут расходиться), а смотрит, меняется ли счётчик.
 *
 * <p>{@code <prefix>commands} — очередь команд: прокси добавляет строку с подписью HMAC, нужный бэкенд
 * её забирает (DELETE) и выполняет.
 *
 * <p>Только стандартный SQL (UPDATE → INSERT вместо UPSERT), поэтому один код работает на MySQL, MariaDB и
 * PostgreSQL. Все методы потокобезопасны; при SQLException владелец должен вызвать {@link #close()} и повторить позже.
 */
public final class DbBus {

    public record ServerRow(String key, String name, String display, String platform, String version, long beat) {
    }

    public record Command(String id, String reason, String sig) {
    }

    private final DbSettings settings;
    private final String serversTable;
    private final String commandsTable;
    private Connection connection;

    public DbBus(DbSettings settings) {
        this.settings = settings;
        String prefix = settings.tablePrefix() == null ? "" : settings.tablePrefix();
        this.serversTable = prefix + "servers";
        this.commandsTable = prefix + "commands";
    }

    // ------------------------------------------------------------------ соединение

    /** Открывает соединение (если нужно) и создаёт таблицы. */
    public synchronized void ensureConnected() throws SQLException {
        connection();
    }

    public synchronized void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // всё равно закрываем
            }
            connection = null;
        }
    }

    private Connection connection() throws SQLException {
        if (connection != null) {
            try {
                if (!connection.isClosed()) {
                    return connection;
                }
            } catch (SQLException ignored) {
                // откроем заново
            }
            connection = null;
        }
        Connection opened = open();
        try {
            createTables(opened);
        } catch (SQLException e) {
            try {
                opened.close();
            } catch (SQLException ignored) {
                // не удалось — не страшно
            }
            throw e;
        }
        connection = opened;
        return opened;
    }

    private Connection open() throws SQLException {
        String error = settings.validate();
        if (error != null) {
            throw new SQLException(error);
        }

        String extra = settings.params() == null ? "" : settings.params().trim();
        while (extra.startsWith("?") || extra.startsWith("&")) {
            extra = extra.substring(1);
        }
        String suffix = extra.isEmpty() ? "" : "?" + extra;

        Properties props = new Properties();
        props.setProperty("user", settings.user() == null ? "" : settings.user());
        props.setProperty("password", settings.password() == null ? "" : settings.password());

        Driver driver;
        String url;
        if (settings.type() == ConnectionType.POSTGRESQL) {
            url = "jdbc:postgresql://" + settings.host() + ":" + settings.port() + "/" + settings.database() + suffix;
            props.setProperty("connectTimeout", "5");   // секунды
            props.setProperty("socketTimeout", "15");   // секунды
            driver = new org.postgresql.Driver();
        } else {
            // MYSQL и MARIADB: один и тот же драйвер MariaDB Connector/J
            url = "jdbc:mariadb://" + settings.host() + ":" + settings.port() + "/" + settings.database() + suffix;
            props.setProperty("connectTimeout", "5000"); // миллисекунды
            props.setProperty("socketTimeout", "15000"); // миллисекунды
            driver = new org.mariadb.jdbc.Driver();
        }

        // Драйвер подгружает свои плагины через ServiceLoader — ему нужен загрузчик классов нашего плагина
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(DbBus.class.getClassLoader());
        try {
            Connection opened = driver.connect(url, props);
            if (opened == null) {
                throw new SQLException("драйвер не принял адрес базы");
            }
            return opened;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private void createTables(Connection c) throws SQLException {
        // utf8mb4 — чтобы русский текст не превращался в «????» на старых MySQL; в PostgreSQL кодировка задаётся базой
        String tail = settings.type() == ConnectionType.POSTGRESQL ? "" : " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";
        try (Statement st = c.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + serversTable + " ("
                    + "server_key VARCHAR(64) NOT NULL PRIMARY KEY, "
                    + "server_name VARCHAR(64) NOT NULL, "
                    + "display_name VARCHAR(128) NOT NULL, "
                    + "platform VARCHAR(128) NOT NULL, "
                    + "plugin_version VARCHAR(32) NOT NULL, "
                    + "beat BIGINT NOT NULL)" + tail);
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + commandsTable + " ("
                    + "id VARCHAR(36) NOT NULL PRIMARY KEY, "
                    + "server_key VARCHAR(64) NOT NULL, "
                    + "reason VARCHAR(512) NOT NULL, "
                    + "sig VARCHAR(64) NOT NULL, "
                    + "created_at BIGINT NOT NULL)" + tail);
        }
    }

    // ------------------------------------------------------------------ операции бэкенда

    /** «Я жив»: обновляет строку сервера (или создаёт её) и увеличивает счётчик beat. */
    public synchronized void heartbeat(String serverKey, String serverName, String display,
                                       String platform, String version) throws SQLException {
        Connection c = connection();
        try (PreparedStatement update = c.prepareStatement("UPDATE " + serversTable
                + " SET server_name = ?, display_name = ?, platform = ?, plugin_version = ?, beat = beat + 1"
                + " WHERE server_key = ?")) {
            update.setString(1, cut(serverName, 64));
            update.setString(2, cut(display, 128));
            update.setString(3, cut(platform, 128));
            update.setString(4, cut(version, 32));
            update.setString(5, serverKey);
            if (update.executeUpdate() > 0) {
                return;
            }
        }
        try (PreparedStatement insert = c.prepareStatement("INSERT INTO " + serversTable
                + " (server_key, server_name, display_name, platform, plugin_version, beat) VALUES (?, ?, ?, ?, ?, 1)")) {
            insert.setString(1, serverKey);
            insert.setString(2, cut(serverName, 64));
            insert.setString(3, cut(display, 128));
            insert.setString(4, cut(platform, 128));
            insert.setString(5, cut(version, 32));
            insert.executeUpdate();
        }
    }

    /** Бэкенд выключается — убираем его строку, чтобы прокси сразу увидел, что плагина нет. */
    public synchronized void removeServer(String serverKey) throws SQLException {
        try (PreparedStatement st = connection().prepareStatement("DELETE FROM " + serversTable + " WHERE server_key = ?")) {
            st.setString(1, serverKey);
            st.executeUpdate();
        }
    }

    /** При запуске бэкенда выкидываем «протухшие» команды, чтобы он не перезагрузился из-за старой записи. */
    public synchronized void dropCommandsFor(String serverKey) throws SQLException {
        try (PreparedStatement st = connection().prepareStatement("DELETE FROM " + commandsTable + " WHERE server_key = ?")) {
            st.setString(1, serverKey);
            st.executeUpdate();
        }
    }

    public synchronized List<Command> pollCommands(String serverKey) throws SQLException {
        List<Command> out = new ArrayList<>();
        try (PreparedStatement st = connection().prepareStatement(
                "SELECT id, reason, sig FROM " + commandsTable + " WHERE server_key = ?")) {
            st.setString(1, serverKey);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    out.add(new Command(rs.getString(1), rs.getString(2), rs.getString(3)));
                }
            }
        }
        return out;
    }

    /** Забирает команду: true — именно мы её удалили и должны выполнить. */
    public synchronized boolean claim(String id) throws SQLException {
        try (PreparedStatement st = connection().prepareStatement("DELETE FROM " + commandsTable + " WHERE id = ?")) {
            st.setString(1, id);
            return st.executeUpdate() > 0;
        }
    }

    // ------------------------------------------------------------------ операции прокси

    public synchronized List<ServerRow> readServers() throws SQLException {
        List<ServerRow> out = new ArrayList<>();
        try (Statement st = connection().createStatement();
             ResultSet rs = st.executeQuery("SELECT server_key, server_name, display_name, platform, plugin_version, beat FROM "
                     + serversTable)) {
            while (rs.next()) {
                out.add(new ServerRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getLong(6)));
            }
        }
        return out;
    }

    public synchronized void insertCommand(String id, String serverKey, String reason, String sig,
                                           long createdAtMillis) throws SQLException {
        try (PreparedStatement st = connection().prepareStatement("INSERT INTO " + commandsTable
                + " (id, server_key, reason, sig, created_at) VALUES (?, ?, ?, ?, ?)")) {
            st.setString(1, id);
            st.setString(2, serverKey);
            st.setString(3, cut(reason, 512));
            st.setString(4, sig);
            st.setLong(5, createdAtMillis);
            st.executeUpdate();
        }
    }

    /** Убирает команды, которые никто не забрал (created_at пишет и сравнивает только прокси — часы не важны). */
    public synchronized void deleteExpiredCommands(long olderThanMillis) throws SQLException {
        try (PreparedStatement st = connection().prepareStatement("DELETE FROM " + commandsTable + " WHERE created_at < ?")) {
            st.setLong(1, olderThanMillis);
            st.executeUpdate();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
