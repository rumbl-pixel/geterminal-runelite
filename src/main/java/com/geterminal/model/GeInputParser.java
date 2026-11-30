package com.geterminal.model;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Parses OSRS GE chatbox numeric inputs including commas, trailing cursor '*', and k/m/b suffixes.
 */
public final class GeInputParser {
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)?$");
    private static final BigDecimal MAX_LONG_DEC = BigDecimal.valueOf(Long.MAX_VALUE);

    private GeInputParser() {
    }

    public static long parseGpInput(String raw) {
        if (raw == null) {
            return -1L;
        }
        String s = raw.trim().replace(",", "").replace("_", "");
        while (s.endsWith("*")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return -1L;
        }

        s = s.toLowerCase(Locale.ROOT);
        if (s.endsWith("gp")) {
            s = s.substring(0, s.length() - 2).trim();
        }
        if (s.isEmpty()) {
            return -1L;
        }

        long multiplier = 1L;
        char last = s.charAt(s.length() - 1);
        if (last == 'k') {
            multiplier = 1_000L;
            s = s.substring(0, s.length() - 1).trim();
        } else if (last == 'm') {
            multiplier = 1_000_000L;
            s = s.substring(0, s.length() - 1).trim();
        } else if (last == 'b') {
            multiplier = 1_000_000_000L;
            s = s.substring(0, s.length() - 1).trim();
        }

        if (s.isEmpty() || !DECIMAL_PATTERN.matcher(s).matches()) {
            return -1L;
        }

        try {
            BigDecimal dec = new BigDecimal(s);
            if (dec.signum() < 0) {
                return -1L;
            }
            BigDecimal scaled = dec.multiply(BigDecimal.valueOf(multiplier));
            if (scaled.compareTo(MAX_LONG_DEC) > 0) {
                return -1L;
            }
            long val = scaled.longValue();
            return val < 0L ? -1L : val;
        } catch (NumberFormatException | ArithmeticException ex) {
            return -1L;
        }
    }
}
