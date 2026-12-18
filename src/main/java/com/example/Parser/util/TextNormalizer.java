package com.example.Parser.util;

/**
 * Небольшие операции над строками без компиляции регулярных выражений на
 * каждом вызове. Используются в горячем пути разбора и записи истории.
 */
public final class TextNormalizer {

    private TextNormalizer() {
    }

    /**
     * Заменяет любые последовательности пробельных символов (включая NBSP)
     * одним обычным пробелом и убирает пробелы по краям.
     */
    public static String collapseWhitespace(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }

        StringBuilder result = new StringBuilder(value.length());
        boolean pendingSpace = false;

        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);

            if (Character.isWhitespace(current) || Character.isSpaceChar(current)) {
                if (result.length() > 0) {
                    pendingSpace = true;
                }
            } else {
                if (pendingSpace) {
                    result.append(' ');
                    pendingSpace = false;
                }

                result.append(current);
            }
        }

        return result.toString();
    }

    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value == null ? "" : value;
        }

        return value.substring(0, maxLength);
    }
}
