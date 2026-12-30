package gg.moonrise.engine.telemetry;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.function.DoubleSupplier;

/**
 * Exponential backoff with jitter that never undercuts the collector's {@code Retry-After}.
 *
 * @param initial wait after the first failure
 * @param max     longest wait between attempts, unless the collector asks for more
 * @param random  source of jitter in {@code [0, 1)}
 */
record RetryPolicy(Duration initial, Duration max, DoubleSupplier random) {

    private static final Duration MAX_RETRY_AFTER = Duration.ofDays(1);
    /** Wait after responses that only a new plugin version or a fixed collector can change, such as a refused key. */
    private static final Duration MISCONFIGURED = Duration.ofHours(1);

    long nanos(int failures, int httpStatus, String retryAfter) {
        double backoff = initial.toNanos() * Math.pow(2, Math.min(failures - 1, 40));
        double limit = isMisconfigured(httpStatus) ? MISCONFIGURED.toNanos() : max.toNanos();
        if (isMisconfigured(httpStatus)) backoff = limit;

        // Between half of and the full backoff, so that servers that failed together do not return together.
        double wait = Math.min(backoff, limit) * (0.5 + random.getAsDouble() / 2);
        double requested = parse(retryAfter).toNanos() * (1 + random.getAsDouble() / 5);
        return (long) Math.max(wait, requested);
    }

    /**
     * Whether the collector confirmed that it stored the report. Any other success comes from something else at that
     * address, such as a web page.
     */
    static boolean isDelivered(int httpStatus) {
        return httpStatus == 204;
    }

    /**
     * Whether the collector refused the content itself, so that the same body can never succeed.
     */
    static boolean isRejected(int httpStatus) {
        return switch (httpStatus) {
            case 400, 409, 413, 415, 422 -> true;
            default -> false;
        };
    }

    private static boolean isMisconfigured(int httpStatus) {
        return httpStatus >= 200 && httpStatus < 500 && httpStatus != 408 && httpStatus != 425 && httpStatus != 429;
    }

    private static Duration parse(String retryAfter) {
        if (retryAfter == null) return Duration.ZERO;

        Duration wait;
        String value = retryAfter.strip();
        try {
            wait = value.matches("\\d{1,9}")
                    ? Duration.ofSeconds(Long.parseLong(value))
                    : Duration.between(ZonedDateTime.now(), ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME));
        } catch (DateTimeParseException e) {
            return Duration.ZERO;
        }
        if (wait.isNegative()) return Duration.ZERO;
        return wait.compareTo(MAX_RETRY_AFTER) > 0 ? MAX_RETRY_AFTER : wait;
    }
}
