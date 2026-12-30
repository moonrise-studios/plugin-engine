package gg.moonrise.engine.telemetry;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class TextTest {

    @Test
    void keepsCleanTextWithoutCopying() {
        String text = "SQLite \"v3\" \\ local";
        assertSame(text, Text.clean(text));
    }

    @Test
    void removesControlCharactersAndSurroundingSpace() {
        assertEquals("a b", Text.clean("\u0000 \u00A0a\u0007 b\u0085\n\u2003"));
        assertEquals("", Text.clean(" \t\u00A0\u2028\u0000"));
        assertEquals("Unknown", Text.clean("\n", "Unknown"));
        assertEquals("Unknown", Text.clean(null, "Unknown"));
    }

    @Test
    void cutsAtCharacterBoundaries() {
        assertEquals("a".repeat(96), Text.clean("a".repeat(97)));
        // 95 bytes of ASCII leave no room for a two-byte character.
        assertEquals("a".repeat(95), Text.clean("a".repeat(95) + "é"));
        String emoji = Text.clean("\uD83D\uDE00".repeat(50));
        assertEquals(96, emoji.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(24, emoji.codePointCount(0, emoji.length()));
        // Cutting can expose a space.
        assertEquals("a".repeat(95), Text.clean("a".repeat(95) + " b"));
    }

    @Test
    void replacesUnpairedSurrogates() {
        assertEquals("a\uFFFDb", Text.clean("a\uD83Db"));
    }

    @Test
    void measuresUtf8() {
        String text = "aé€\uD83D\uDE00";
        assertEquals(text.getBytes(StandardCharsets.UTF_8).length, Text.utf8Length(text, 0, text.length()));
    }

    @Test
    void escapesJson() {
        assertEquals("\"a\\\"b\\\\c\"", Text.quote(new StringBuilder(), "a\"b\\c").toString());
    }
}
