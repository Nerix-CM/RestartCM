package dev.nerix.restartcm.common;

import java.util.regex.Pattern;

/** Настройки подключения к базе данных (одинаковые по смыслу на прокси и на бэкенде). */
public record DbSettings(
        ConnectionType type,
        String host,
        int port,
        String database,
        String user,
        String password,
        String tablePrefix,
        String params,
        int pollIntervalMs,
        int heartbeatSeconds,
        int offlineAfterSeconds) {

    private static final Pattern PREFIX = Pattern.compile("^[A-Za-z0-9_]{0,32}$");

    /** @return текст ошибки, либо null, если настройки корректны */
    public String validate() {
        if (type == null || !type.isDatabase()) {
            return "тип связи не является базой данных";
        }
        if (host == null || host.isBlank()) {
            return "не задан database.host";
        }
        if (port < 1 || port > 65535) {
            return "database.port должен быть от 1 до 65535";
        }
        if (database == null || database.isBlank()) {
            return "не задан database.name";
        }
        if (!PREFIX.matcher(tablePrefix == null ? "" : tablePrefix).matches()) {
            return "database.table-prefix: допустимы только латиница, цифры и _ (до 32 символов)";
        }
        return null;
    }
}
