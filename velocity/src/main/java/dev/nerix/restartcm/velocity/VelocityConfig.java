package dev.nerix.restartcm.velocity;

import dev.nerix.restartcm.common.ConnectionType;
import dev.nerix.restartcm.common.DbSettings;
import dev.nerix.restartcm.common.Protocol;
import net.kyori.adventure.bossbar.BossBar;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Конфиг Velocity-части. Значения из файла накладываются поверх встроенного шаблона,
 * поэтому новые ключи в будущих версиях подхватятся сами.
 */
final class VelocityConfig {

    private static final String TEMPLATE = "/velocity-config.yml";

    private final Map<String, Object> root;

    private VelocityConfig(Map<String, Object> root) {
        this.root = root;
    }

    static VelocityConfig load(Path dataDirectory) throws IOException {
        Files.createDirectories(dataDirectory);
        String template = readTemplate();
        Path file = dataDirectory.resolve("config.yml");
        if (Files.notExists(file)) {
            String secret = Protocol.newNonce() + Protocol.newNonce();
            Files.writeString(file, template.replace("%SECRET%", secret), StandardCharsets.UTF_8);
        }
        Map<String, Object> defaults = parse(template);
        Map<String, Object> user = parse(Files.readString(file, StandardCharsets.UTF_8));
        return new VelocityConfig(merge(defaults, user));
    }

    private static String readTemplate() throws IOException {
        try (InputStream in = VelocityConfig.class.getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new IOException("В jar нет файла " + TEMPLATE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String yaml) {
        Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        if (loaded instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> merge(Map<String, Object> base, Map<String, Object> override) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        for (Map.Entry<String, Object> entry : override.entrySet()) {
            Object current = out.get(entry.getKey());
            if (current instanceof Map<?, ?> currentMap && entry.getValue() instanceof Map<?, ?> overrideMap) {
                out.put(entry.getKey(), merge((Map<String, Object>) currentMap, (Map<String, Object>) overrideMap));
            } else {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- низкоуровневые геттеры

    private Object get(String path) {
        Object current = root;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current;
    }

    private String str(String path, String def) {
        Object value = get(path);
        return value == null ? def : String.valueOf(value);
    }

    private int num(String path, int def) {
        Object value = get(path);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(value.toString().trim());
            } catch (NumberFormatException ignored) {
                // используем значение по умолчанию
            }
        }
        return def;
    }

    private boolean flag(String path, boolean def) {
        Object value = get(path);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value != null) {
            return Boolean.parseBoolean(value.toString().trim());
        }
        return def;
    }

    private Set<Integer> intSet(String path) {
        Set<Integer> out = new HashSet<>();
        if (get(path) instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item instanceof Number number) {
                    out.add(number.intValue());
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- network / restart

    /** @return способ связи, либо null, если в конфиге неизвестное значение */
    ConnectionType connectionType() {
        return ConnectionType.parse(str("network.type", "PORT"));
    }

    String connectionTypeRaw() {
        return str("network.type", "PORT");
    }

    DbSettings dbSettings(ConnectionType type) {
        return new DbSettings(
                type,
                str("network.database.host", "127.0.0.1").trim(),
                num("network.database.port", 3306),
                str("network.database.name", "restartcm").trim(),
                str("network.database.user", "restartcm"),
                str("network.database.password", ""),
                str("network.database.table-prefix", "restartcm_").trim(),
                str("network.database.params", ""),
                num("network.database.poll-interval-ms", 1000),
                5,
                num("network.database.offline-after-seconds", 20));
    }

    String bindHost() {
        return str("network.bind-host", "127.0.0.1").trim();
    }

    int port() {
        return num("network.port", Protocol.DEFAULT_PORT);
    }

    String secret() {
        return str("network.secret", "").trim();
    }

    int defaultTime() {
        return Math.max(0, num("restart.default-time", 60));
    }

    int maxTime() {
        return Math.max(1, num("restart.max-time", 3600));
    }

    String defaultReason() {
        return str("restart.default-reason", "");
    }

    String proxyName() {
        return str("restart.proxy-name", "прокси");
    }

    /** Что писать в {target}, когда перезагружается весь сервер целиком. */
    String allName() {
        return str("restart.all-name", "всего сервера");
    }

    boolean strict() {
        return flag("restart.strict", false);
    }

    String proxyKickMessage() {
        return str("restart.proxy-kick-message", "&cПрокси перезагружается");
    }

    int shutdownDelayMs() {
        return Math.max(0, num("restart.proxy-shutdown-delay-ms", 1500));
    }

    // ---------------------------------------------------------------- bossbar

    boolean bossbarEnabled() {
        return flag("bossbar.enabled", true);
    }

    String bossbarText() {
        return str("bossbar.text", "&c{target} &7| &e{time}");
    }

    BossBar.Color bossbarColor() {
        try {
            return BossBar.Color.valueOf(str("bossbar.color", "RED").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BossBar.Color.RED;
        }
    }

    BossBar.Overlay bossbarOverlay() {
        try {
            return BossBar.Overlay.valueOf(str("bossbar.overlay", "PROGRESS").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BossBar.Overlay.PROGRESS;
        }
    }

    // ---------------------------------------------------------------- title

    boolean titleEnabled() {
        return flag("title.enabled", true);
    }

    int titleFadeIn() {
        return Math.max(0, num("title.fade-in", 5));
    }

    int titleStay() {
        return Math.max(0, num("title.stay", 50));
    }

    int titleFadeOut() {
        return Math.max(0, num("title.fade-out", 10));
    }

    Set<Integer> titleShowAt() {
        return intSet("title.show-at");
    }

    int titleFinalCountdown() {
        return Math.max(0, num("title.final-countdown", 10));
    }

    String titleTitle() {
        return str("title.title", "");
    }

    String titleSubtitle() {
        return str("title.subtitle", "");
    }

    String titleFinalTitle() {
        return str("title.final-title", "");
    }

    String titleFinalSubtitle() {
        return str("title.final-subtitle", "");
    }

    // ---------------------------------------------------------------- chat

    boolean chatEnabled() {
        return flag("chat.enabled", true);
    }

    Set<Integer> chatAnnounceAt() {
        return intSet("chat.announce-at");
    }

    String chatText() {
        return str("chat.text", "");
    }

    String chatCancelled() {
        return str("chat.cancelled", "");
    }

    // ---------------------------------------------------------------- messages

    String message(String key) {
        Object value = get("messages." + key);
        if (value instanceof Collection<?> lines) {
            List<String> out = new ArrayList<>();
            for (Object line : lines) {
                out.add(String.valueOf(line));
            }
            return String.join("\n", out);
        }
        return value == null ? key : String.valueOf(value);
    }

    List<String> messageLines(String key) {
        Object value = get("messages." + key);
        if (value instanceof Collection<?> lines) {
            List<String> out = new ArrayList<>();
            for (Object line : lines) {
                out.add(String.valueOf(line));
            }
            return out;
        }
        return List.of(value == null ? key : String.valueOf(value));
    }
}
