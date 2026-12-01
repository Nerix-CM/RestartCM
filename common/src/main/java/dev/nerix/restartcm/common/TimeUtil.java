package dev.nerix.restartcm.common;

import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Разбор и форматирование времени: {@code 30}, {@code 90s}, {@code 5m}, {@code 1h30m}, {@code 2мин}. */
public final class TimeUtil {

    private static final Pattern PLAIN = Pattern.compile("^\\d+$");
    private static final Pattern DURATION = Pattern.compile(
            "^(?:(\\d+)\\s*(?:h|ч))?(?:(\\d+)\\s*(?:min|мин|m|м))?(?:(\\d+)\\s*(?:sec|сек|s|с))?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final long HUGE = 10_000_000L;

    private TimeUtil() {
    }

    /** @return секунды, либо empty, если строка не похожа на время. */
    public static OptionalInt parse(String input) {
        if (input == null) {
            return OptionalInt.empty();
        }
        String text = input.trim();
        if (text.isEmpty()) {
            return OptionalInt.empty();
        }
        if (PLAIN.matcher(text).matches()) {
            return OptionalInt.of(cap(number(text)));
        }
        Matcher m = DURATION.matcher(text);
        if (!m.matches()) {
            return OptionalInt.empty();
        }
        if (m.group(1) == null && m.group(2) == null && m.group(3) == null) {
            return OptionalInt.empty();
        }
        long total = 0;
        if (m.group(1) != null) {
            total += number(m.group(1)) * 3600L;
        }
        if (m.group(2) != null) {
            total += number(m.group(2)) * 60L;
        }
        if (m.group(3) != null) {
            total += number(m.group(3));
        }
        return OptionalInt.of(cap(total));
    }

    /** 3725 → «1 ч 2 мин 5 сек». */
    public static String format(int totalSeconds) {
        if (totalSeconds <= 0) {
            return "0 сек";
        }
        int h = totalSeconds / 3600;
        int m = (totalSeconds % 3600) / 60;
        int s = totalSeconds % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0) {
            sb.append(h).append(" ч");
        }
        if (m > 0) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(m).append(" мин");
        }
        if (s > 0) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(s).append(" сек");
        }
        return sb.toString();
    }

    private static long number(String digits) {
        if (digits.length() > 7) {
            return HUGE;
        }
        return Long.parseLong(digits);
    }

    private static int cap(long value) {
        return (int) Math.min(value, Integer.MAX_VALUE);
    }
}
