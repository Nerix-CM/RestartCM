package dev.nerix.restartcm.bukkit;

import dev.nerix.restartcm.common.Protocol;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Держит постоянное соединение с Velocity-частью (с автоматическим переподключением).
 * Благодаря этому прокси знает, что плагин на сервере установлен, и может послать команду RESTART
 * даже тогда, когда на сервере нет ни одного игрока.
 */
final class ProxyClient implements LinkClient, Runnable {

    private final RestartCMBukkit plugin;
    private final String serverName;
    private final String host;
    private final int port;
    private final String secret;
    private final int reconnectSeconds;
    private final String platform;
    private final String version;
    private final String display;

    private volatile boolean running;
    private volatile boolean connected;
    private volatile Socket socket;
    private volatile DataOutputStream out;
    private volatile boolean sessionWasUp;
    private boolean failureLogged;

    private Thread thread;
    private ScheduledExecutorService keepAlive;

    ProxyClient(RestartCMBukkit plugin, String serverName, String host, int port, String secret,
                int reconnectSeconds, String platform, String version, String display) {
        this.plugin = plugin;
        this.serverName = serverName;
        this.host = host;
        this.port = port;
        this.secret = secret;
        this.reconnectSeconds = Math.max(1, reconnectSeconds);
        this.platform = platform;
        this.version = version;
        this.display = display;
    }

    @Override
    public void start() {
        running = true;
        thread = new Thread(this, "RestartCM-proxy-link");
        thread.setDaemon(true);
        thread.start();

        keepAlive = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "RestartCM-keepalive");
            t.setDaemon(true);
            return t;
        });
        keepAlive.scheduleWithFixedDelay(this::sendKeepAlive,
                Protocol.KEEPALIVE_SECONDS, Protocol.KEEPALIVE_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void stop() {
        running = false;
        closeQuietly(socket);
        if (thread != null) {
            thread.interrupt();
        }
        if (keepAlive != null) {
            keepAlive.shutdownNow();
        }
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public String describe() {
        return "PORT " + address();
    }

    String address() {
        return host + ":" + port;
    }

    // ------------------------------------------------------------------ цикл подключения

    @Override
    public void run() {
        while (running) {
            try {
                session();
            } catch (IOException | RuntimeException e) {
                if (!running) {
                    break;
                }
                if (sessionWasUp) {
                    plugin.getLogger().warning("Связь с прокси потеряна (" + e.getMessage()
                            + "). Переподключение каждые " + reconnectSeconds + " с.");
                    failureLogged = true;
                } else if (!failureLogged) {
                    plugin.getLogger().warning("Не удалось подключиться к прокси " + address() + ": " + e.getMessage()
                            + ". Буду пробовать каждые " + reconnectSeconds + " с (повторно в лог не пишу).");
                    failureLogged = true;
                }
            }
            sessionWasUp = false;
            connected = false;
            out = null;

            if (!running) {
                break;
            }
            try {
                Thread.sleep(reconnectSeconds * 1000L);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void session() throws IOException {
        try (Socket s = new Socket()) {
            socket = s;
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setTcpNoDelay(true);
            s.setSoTimeout(Protocol.HANDSHAKE_TIMEOUT_MILLIS);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            DataOutputStream output = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));

            // 1. Прокси должен доказать, что знает секрет
            if (!Protocol.HELLO.equals(in.readUTF())) {
                throw new IOException("неожиданный ответ — это точно порт RestartCM?");
            }
            String nonce = in.readUTF();
            String proxyProof = in.readUTF();
            if (!Protocol.matches(Protocol.proof(secret, Protocol.ROLE_PROXY, nonce, ""), proxyProof)) {
                // сообщение попадёт в лог один раз (см. run()), без спама при каждой попытке
                throw new IOException("секрет не совпал — проверьте proxy.secret в config.yml и network.secret на прокси");
            }

            // 2. Представляемся
            output.writeUTF(Protocol.AUTH);
            output.writeUTF(serverName);
            output.writeUTF(Protocol.proof(secret, Protocol.ROLE_BACKEND, nonce, serverName));
            output.writeUTF(platform);
            output.writeUTF(version);
            output.writeUTF(display);
            output.flush();

            String reply = in.readUTF();
            if (!Protocol.OK.equals(reply)) {
                String why = Protocol.DENY.equals(reply) ? in.readUTF() : reply;
                throw new IOException("прокси отклонил подключение: " + why);
            }

            s.setSoTimeout(Protocol.TIMEOUT_MILLIS);
            out = output;
            connected = true;
            sessionWasUp = true;
            failureLogged = false;
            plugin.getLogger().info("Подключено к прокси " + address() + " как '" + serverName + "'");

            // 3. Слушаем команды
            while (running) {
                String type = in.readUTF();
                switch (type) {
                    case Protocol.KEEPALIVE -> {
                        // просто признак жизни
                    }
                    case Protocol.RESTART -> plugin.handleRestartRequest(in.readUTF());
                    default -> throw new IOException("неизвестный пакет '" + type + "'");
                }
            }
        } finally {
            connected = false;
            out = null;
        }
    }

    private void sendKeepAlive() {
        DataOutputStream output = out;
        if (output == null) {
            return;
        }
        try {
            synchronized (output) {
                output.writeUTF(Protocol.KEEPALIVE);
                output.flush();
            }
        } catch (IOException e) {
            closeQuietly(socket);
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) {
            return;
        }
        try {
            s.close();
        } catch (IOException ignored) {
            // уже закрыт
        }
    }
}
