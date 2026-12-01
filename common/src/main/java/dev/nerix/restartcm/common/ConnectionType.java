package dev.nerix.restartcm.common;

import java.util.Locale;

/** Способ связи прокси ⇄ бэкенд. Должен совпадать на прокси и на всех бэкендах. */
public enum ConnectionType {
    /** Прямое TCP-соединение по порту. */
    PORT,
    /** Общая база данных MySQL (драйвер MariaDB Connector/J умеет работать и с MySQL). */
    MYSQL,
    /** Общая база данных MariaDB. */
    MARIADB,
    /** Общая база данных PostgreSQL. */
    POSTGRESQL;

    public boolean isDatabase() {
        return this != PORT;
    }

    /** @return способ связи, либо null, если название неизвестно */
    public static ConnectionType parse(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim().toUpperCase(Locale.ROOT);
        if (value.equals("POSTGRES") || value.equals("PGSQL")) {
            return POSTGRESQL;
        }
        for (ConnectionType type : values()) {
            if (type.name().equals(value)) {
                return type;
            }
        }
        return null;
    }
}
