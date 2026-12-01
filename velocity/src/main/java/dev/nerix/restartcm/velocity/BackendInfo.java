package dev.nerix.restartcm.velocity;

/**
 * Что прокси знает о подключённом бэкенде.
 *
 * @param name     имя сервера, как его прислал бэкенд (server-name)
 * @param display  русское название для боссбара и чата (display-name)
 * @param platform например «Paper 1.21.8-R0.1-SNAPSHOT»
 * @param version  версия плагина на бэкенде
 */
record BackendInfo(String name, String display, String platform, String version) {
}
