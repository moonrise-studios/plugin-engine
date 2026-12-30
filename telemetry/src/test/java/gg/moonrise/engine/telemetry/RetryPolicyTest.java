package gg.moonrise.engine.telemetry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryPolicyTest {

    private static final Duration INITIAL = Duration.ofSeconds(30);
    private static final Duration MAX = Duration.ofMinutes(10);

    private final RetryPolicy earliest = new RetryPolicy(INITIAL, MAX, () -> 0);
    private final RetryPolicy latest = new RetryPolicy(INITIAL, MAX, () -> 1);

    @Test
    void doublesUpToTheMaximum() {
        assertEquals(15, seconds(earliest, 1, 503, null));
        assertEquals(30, seconds(latest, 1, 503, null));
        assertEquals(60, seconds(latest, 2, 0, null));
        assertEquals(120, seconds(latest, 3, 0, null));
        assertEquals(600, seconds(latest, 6, 0, null));
        assertEquals(600, seconds(latest, Integer.MAX_VALUE, 0, null));
        assertEquals(300, seconds(earliest, Integer.MAX_VALUE, 0, null));
    }

    @Test
    void neverUndercutsRetryAfter() {
        assertEquals(120, seconds(earliest, 1, 429, "120"));
        assertEquals(144, seconds(latest, 1, 429, " 120 "));
        assertEquals(30, seconds(latest, 1, 429, "1"));
        assertEquals(Duration.ofDays(1).toSeconds(), seconds(earliest, 1, 503, "999999999"));

        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(30));
        long wait = seconds(earliest, 1, 503, date);
        assertTrue(wait > 1700 && wait <= 1800, "wait " + wait);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "soon", "-5", "99999999999999999999", "Thu, 01 Jan 1970 00:00:00 GMT"})
    void ignoresUnusableRetryAfter(String retryAfter) {
        assertEquals(30, seconds(latest, 1, 503, retryAfter));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 202, 301, 401, 403, 404})
    void backsOffForLongWhenOnlyAChangeCanHelp(int status) {
        assertEquals(1800, seconds(earliest, 1, status, null));
        assertEquals(3600, seconds(latest, 1, status, null));
    }

    private static long seconds(RetryPolicy policy, int failures, int status, String retryAfter) {
        return Duration.ofNanos(policy.nanos(failures, status, retryAfter)).toSeconds();
    }
}
