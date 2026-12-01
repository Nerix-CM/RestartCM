package dev.nerix.restartcm.bukkit;

import org.bukkit.ChatColor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** &-коды и HEX (&#rrggbb) без Adventure — чтобы работало и на Spigot. */
final class Colors {

    private static final Pattern HEX = Pattern.compile("&#([A-Fa-f0-9]{6})");
    private static final String SECTION = "\u00A7";

    private Colors() {
    }

    static String translate(String text) {
        if (text == null) {
            return "";
        }
        Matcher matcher = HEX.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            StringBuilder replacement = new StringBuilder(SECTION).append('x');
            for (char c : matcher.group(1).toCharArray()) {
                replacement.append(SECTION).append(c);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement.toString()));
        }
        matcher.appendTail(out);
        return ChatColor.translateAlternateColorCodes('&', out.toString());
    }
}
