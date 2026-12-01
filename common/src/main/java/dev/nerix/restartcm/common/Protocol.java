package dev.nerix.restartcm.common;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Протокол связи «прокси (Velocity) ⇄ бэкенд (Spigot/Paper/Bukkit)».
 *
 * <p>Бэкенд сам подключается к прокси по TCP (поэтому работает даже когда на сервере нет игроков —
 * в отличие от plugin messaging). Кадры — это последовательность строк {@code DataOutputStream#writeUTF}.
 *
 * <pre>
 * прокси  → бэкенд : HELLO, nonce, proof(proxy)
 * бэкенд  → прокси : AUTH, имя сервера, proof(backend), платформа, версия плагина, русское название
 * прокси  → бэкенд : OK   |   DENY, причина
 * дальше  ⇄        : KEEPALIVE (обе стороны, раз в 10 с)
 * прокси  → бэкенд : RESTART, причина
 * </pre>
 *
 * Proof — это HMAC-SHA256 от общего секрета: так обе стороны доказывают знание секрета, не передавая его.
 */
public final class Protocol {

    public static final int DEFAULT_PORT = 25599;

    public static final String HELLO = "HELLO";
    public static final String AUTH = "AUTH";
    public static final String OK = "OK";
    public static final String DENY = "DENY";
    public static final String KEEPALIVE = "KEEPALIVE";
    public static final String RESTART = "RESTART";

    public static final String ROLE_PROXY = "proxy";
    public static final String ROLE_BACKEND = "backend";

    public static final int KEEPALIVE_SECONDS = 10;
    public static final int TIMEOUT_MILLIS = 30_000;
    public static final int HANDSHAKE_TIMEOUT_MILLIS = 5_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private Protocol() {
    }

    /** Случайная строка (base64url), без пробелов. */
    public static String newNonce() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** HMAC-SHA256(secret, role \n nonce \n serverName) в base64url. */
    public static String proof(String secret, String role, String nonce, String serverName) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal((role + '\n' + nonce + '\n' + serverName).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 недоступен", e);
        }
    }

    /**
     * Подпись команды перезагрузки в режиме «через базу данных»:
     * HMAC-SHA256(secret, "command" \n id \n serverKey \n reason).
     */
    public static String commandProof(String secret, String id, String serverKey, String reason) {
        return proof(secret, "command", id, serverKey + '\n' + reason);
    }

    /** Сравнение за постоянное время. */
    public static boolean matches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
