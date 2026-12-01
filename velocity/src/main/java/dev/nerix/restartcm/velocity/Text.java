package dev.nerix.restartcm.velocity;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/** Мелкие помощники для текста: цвета через &amp; (и HEX &amp;#rrggbb) и подстановка плейсхолдеров. */
final class Text {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();

    private Text() {
    }

    static Component color(String text) {
        return LEGACY.deserialize(text == null ? "" : text);
    }

    /** fill("{a} {b}", "{a}", "1", "{b}", "2") → "1 2" */
    static String fill(String text, String... keyValue) {
        if (text == null) {
            return "";
        }
        String result = text;
        for (int i = 0; i + 1 < keyValue.length; i += 2) {
            result = result.replace(keyValue[i], keyValue[i + 1]);
        }
        return result;
    }
}
