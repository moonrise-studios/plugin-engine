package gg.moonrise.engine.telemetry;

/**
 * Makes text acceptable to the collector: not blank, no control characters and at most 96 UTF-8 bytes.
 */
final class Text {

    static final int MAX_BYTES = 96;

    private Text() {
    }

    /**
     * Cleans a value. Already clean ASCII text is returned as is, without allocating.
     *
     * @return the cleaned text, empty when nothing printable is left
     */
    static String clean(String value) {
        return isCleanAscii(value) ? value : rebuild(value);
    }

    /**
     * Cleans a value that must not end up blank.
     */
    static String clean(String value, String fallback) {
        if (value == null) return fallback;

        String cleaned = clean(value);
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    static int utf8Length(CharSequence text, int start, int end) {
        int bytes = 0;
        for (int i = start; i < end; ) {
            int codePoint = Character.codePointAt(text, i);
            bytes += utf8Length(codePoint);
            i += Character.charCount(codePoint);
        }
        return bytes;
    }

    /**
     * Appends a JSON string. The value must already be clean, so only quotes and backslashes need escaping.
     */
    static StringBuilder quote(StringBuilder json, String clean) {
        json.append('"');
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c == '"' || c == '\\') json.append('\\');
            json.append(c);
        }
        return json.append('"');
    }

    private static boolean isCleanAscii(String value) {
        int length = value.length();
        if (length == 0) return true;
        if (length > MAX_BYTES || value.charAt(0) == ' ' || value.charAt(length - 1) == ' ') return false;

        for (int i = 0; i < length; i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }

    private static String rebuild(String value) {
        StringBuilder cleaned = new StringBuilder(Math.min(value.length(), MAX_BYTES));
        int bytes = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);

            if (Character.isISOControl(codePoint) || (cleaned.isEmpty() && isSpace(codePoint))) continue;
            // An unpaired surrogate has no UTF-8 form.
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) codePoint = 0xFFFD;

            bytes += utf8Length(codePoint);
            if (bytes > MAX_BYTES) break;
            cleaned.appendCodePoint(codePoint);
        }

        int end = cleaned.length();
        while (end > 0 && isSpace(cleaned.codePointBefore(end))) {
            end -= Character.charCount(cleaned.codePointBefore(end));
        }
        cleaned.setLength(end);
        return cleaned.toString();
    }

    private static boolean isSpace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }

    private static int utf8Length(int codePoint) {
        if (codePoint < 0x80) return 1;
        if (codePoint < 0x800) return 2;
        return codePoint < 0x10000 ? 3 : 4;
    }
}
