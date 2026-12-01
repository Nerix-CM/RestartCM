package dev.nerix.restartcm.bukkit;

/** Связь бэкенда с Velocity: по порту ({@link ProxyClient}) или через базу данных ({@link DbClient}). */
interface LinkClient {

    void start();

    void stop();

    boolean isConnected();

    /** Например «PORT 127.0.0.1:25599» или «MYSQL 127.0.0.1:3306/restartcm». */
    String describe();
}
