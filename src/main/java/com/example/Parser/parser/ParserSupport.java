package com.example.Parser.parser;

import com.example.Parser.util.TextNormalizer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/**
 * Общие преобразования значений, которые парсеры Habr и Zarplata используют
 * в одинаковом виде. Числа и даты форматируются без создания NumberFormat
 * и без компиляции регулярных выражений на каждый вызов.
 */
final class ParserSupport {

    private ParserSupport() {
    }

    static String formatMoney(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            return "";
        }

        String trimmed = rawValue.trim();

        try {
            BigDecimal amount = new BigDecimal(trimmed);
            String digits = amount
                    .setScale(0, RoundingMode.HALF_EVEN)
                    .toBigInteger()
                    .toString();
            return groupThousands(digits);
        } catch (NumberFormatException exception) {
            return trimmed;
        }
    }

    private static String groupThousands(String digits) {
        boolean negative = digits.startsWith("-");
        String number = negative ? digits.substring(1) : digits;
        int firstGroupSize = number.length() % 3;

        if (firstGroupSize == 0) {
            firstGroupSize = 3;
        }

        StringBuilder result = new StringBuilder(number.length() + number.length() / 3 + 2);

        if (negative) {
            result.append('-');
        }

        int endOfFirstGroup = Math.min(firstGroupSize, number.length());
        result.append(number, 0, endOfFirstGroup);

        for (int index = endOfFirstGroup; index < number.length(); index += 3) {
            result.append(' ').append(number, index, index + 3);
        }

        return result.toString();
    }

    static String currencySymbol(String currency) {
        if (currency == null || currency.isBlank()) {
            return "₽";
        }

        return switch (currency.toUpperCase(Locale.ROOT)) {
            case "RUR", "RUB" -> "₽";
            case "USD" -> "$";
            case "EUR" -> "€";
            default -> currency;
        };
    }

    static String normalizeDate(String value) {
        String normalized = TextNormalizer.collapseWhitespace(value);

        if (hasIsoDatePrefix(normalized)) {
            return normalized.substring(0, 10);
        }

        return normalized;
    }

    private static boolean hasIsoDatePrefix(String value) {
        if (value.length() < 10) {
            return false;
        }

        return isDigit(value.charAt(0))
                && isDigit(value.charAt(1))
                && isDigit(value.charAt(2))
                && isDigit(value.charAt(3))
                && value.charAt(4) == '-'
                && isDigit(value.charAt(5))
                && isDigit(value.charAt(6))
                && value.charAt(7) == '-'
                && isDigit(value.charAt(8))
                && isDigit(value.charAt(9));
    }

    private static boolean isDigit(char value) {
        return value >= '0' && value <= '9';
    }
}
