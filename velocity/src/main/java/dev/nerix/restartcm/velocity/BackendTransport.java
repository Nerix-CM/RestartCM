package dev.nerix.restartcm.velocity;

import java.io.IOException;
import java.util.Optional;

/** Способ связи с бэкендами (порт или база данных). Всё остальное в плагине от способа не зависит. */
interface BackendTransport {

    void start() throws IOException;

    void stop();

    /** @return данные бэкенда, если плагин на нём сейчас на связи */
    Optional<BackendInfo> find(String serverName);

    /** Отправить бэкенду команду перезагрузки. @return false, если связи нет */
    boolean sendRestart(String serverName, String reason);

    /** Краткое описание для логов, например «PORT 0.0.0.0:25599». */
    String describe();

    default boolean isConnected(String serverName) {
        return find(serverName).isPresent();
    }

    /** Заглушка на случай, когда связь не настроена: бэкенды недоступны, перезагрузка самого прокси работает. */
    BackendTransport NONE = new BackendTransport() {
        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public Optional<BackendInfo> find(String serverName) {
            return Optional.empty();
        }

        @Override
        public boolean sendRestart(String serverName, String reason) {
            return false;
        }

        @Override
        public String describe() {
            return "не настроена";
        }
    };
}
