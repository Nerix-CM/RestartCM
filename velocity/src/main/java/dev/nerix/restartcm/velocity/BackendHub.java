package dev.nerix.restartcm.velocity;

import dev.nerix.restartcm.common.Protocol;
import org.slf4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Принимает подключения бэкендов. Само наличие живого соединения под именем сервера
 * и есть «проверка, что плагин установлен на сервере».
 */
final class BackendHub implements BackendTransport {

    /** Подключённый бэкенд. */
    static final class Backend {
        private final BackendInfo info;
        private final Socket socket;
        private final DataOutputStream out;

        Backend(BackendInfo info, Socket socket, DataOutputStream out) {
            this.info = info;
            this.socket = socket;
            this.out = out;
        }

        BackendInfo info() {
            return info;
        }

        synchronized boolean send(String type, String... fields) {
            try {
                out.writeUTF(type);
                for (String field : fields) {
                    out.writeUTF(field);
                }
                out.flush();
                return true;
            } catch (IOException e) {
                close();
                return false;
            }
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // уже закрыт
            }
        }
    }

    private final RestartCMVelocity plugin;
    private final Logger logger;
    private final Map<String, Backend> backends = new ConcurrentHashMap<>();

    private volatile boolean running;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private ScheduledExecutorService keepAlive;
    private String secret = "";

    BackendHub(RestartCMVelocity plugin) {
        this.plugin = plugin;
        this.logger = plugin.logger();
    }

    @Override
    public void start() throws IOException {
        VelocityConfig config = plugin.config();
        secret = config.secret();
        if (secret.isEmpty() || secret.equals("%SECRET%")) {
            throw new IOException("network.secret не задан в config.yml");
        }

        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(InetAddress.getByName(config.bindHost()), config.port()));
        running = true;

        pool = Executors.newCachedThreadPool(daemon("RestartCM-link"));
        keepAlive = Executors.newSingleThreadScheduledExecutor(daemon("RestartCM-keepalive"));
        keepAlive.scheduleWithFixedDelay(this::pingAll,
                Protocol.KEEPALIVE_SECONDS, Protocol.KEEPALIVE_SECONDS, TimeUnit.SECONDS);

        Thread acceptThread = new Thread(this::acceptLoop, "RestartCM-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();

        logger.info("Ожидаю бэкенды на {}:{}", config.bindHost(), config.port());
    }

    @Override
    public String describe() {
        return "PORT " + plugin.config().bindHost() + ":" + plugin.config().port();
    }

    @Override
    public void stop() {
        running = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
            // закрываемся
        }
        for (Backend backend : backends.values()) {
            backend.close();
        }
        backends.clear();
        if (pool != null) {
            pool.shutdownNow();
        }
        if (keepAlive != null) {
            keepAlive.shutdownNow();
        }
    }

    @Override
    public Optional<BackendInfo> find(String serverName) {
        Backend backend = backends.get(key(serverName));
        return backend == null ? Optional.empty() : Optional.of(backend.info());
    }

    @Override
    public boolean sendRestart(String serverName, String reason) {
        Backend backend = backends.get(key(serverName));
        return backend != null && backend.send(Protocol.RESTART, reason);
    }

    // ------------------------------------------------------------------ internals

    private static String key(String serverName) {
        return serverName.toLowerCase(Locale.ROOT);
    }

    private static ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private void pingAll() {
        for (Backend backend : backends.values()) {
            backend.send(Protocol.KEEPALIVE);
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                pool.execute(() -> handle(socket));
            } catch (RejectedExecutionException e) {
                return;
            } catch (IOException e) {
                if (!running) {
                    return;
                }
                logger.warn("Ошибка приёма соединения: {}", e.getMessage());
                try {
                    Thread.sleep(200);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private void handle(Socket socket) {
        Backend backend = null;
        String key = null;
        try (socket) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(Protocol.HANDSHAKE_TIMEOUT_MILLIS);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

            // 1. Приветствие: докажем, что прокси знает секрет
            String nonce = Protocol.newNonce();
            out.writeUTF(Protocol.HELLO);
            out.writeUTF(nonce);
            out.writeUTF(Protocol.proof(secret, Protocol.ROLE_PROXY, nonce, ""));
            out.flush();

            // 2. Бэкенд представляется
            if (!Protocol.AUTH.equals(in.readUTF())) {
                return;
            }
            String name = in.readUTF();
            String proof = in.readUTF();
            String platform = in.readUTF();
            String version = in.readUTF();
            String display = in.readUTF();

            boolean valid = !name.isBlank() && name.length() <= 64
                    && platform.length() <= 128 && version.length() <= 64 && display.length() <= 128
                    && Protocol.matches(Protocol.proof(secret, Protocol.ROLE_BACKEND, nonce, name), proof);
            if (!valid) {
                out.writeUTF(Protocol.DENY);
                out.writeUTF("неверный секрет или имя сервера");
                out.flush();
                logger.warn("Отклонено подключение {}: неверный секрет или имя сервера", socket.getRemoteSocketAddress());
                return;
            }
            out.writeUTF(Protocol.OK);
            out.flush();
            socket.setSoTimeout(Protocol.TIMEOUT_MILLIS);

            // 3. Регистрируем
            key = key(name);
            backend = new Backend(new BackendInfo(name, display.isBlank() ? name : display, platform, version), socket, out);
            Backend previous = backends.put(key, backend);
            if (previous != null) {
                previous.close();
            }
            logger.info("Бэкенд '{}' ({}) подключён: {}, RestartCM {}", name, display, platform, version);
            if (plugin.proxy().getServer(name).isEmpty()) {
                logger.warn("Сервера '{}' нет в velocity.toml — проверьте server-name в config.yml этого бэкенда", name);
            }

            // 4. Читаем, пока жив (бэкенд присылает только KEEPALIVE)
            while (running) {
                String type = in.readUTF();
                if (!Protocol.KEEPALIVE.equals(type)) {
                    logger.warn("Бэкенд '{}' прислал неизвестный пакет '{}', отключаю", name, type);
                    break;
                }
            }
        } catch (EOFException | SocketTimeoutException | SocketException e) {
            // обычный обрыв связи
        } catch (IOException e) {
            logger.debug("Ошибка связи с бэкендом: {}", e.getMessage());
        } finally {
            if (backend != null && key != null && backends.remove(key, backend)) {
                logger.info("Бэкенд '{}' отключился", backend.info().name());
            }
        }
    }
}
