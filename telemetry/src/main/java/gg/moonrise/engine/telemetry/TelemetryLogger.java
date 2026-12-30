package gg.moonrise.engine.telemetry;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Receives the few messages the client logs: a problem when it starts, its recovery, and rejected reports. Messages
 * never contain the write key.
 */
@FunctionalInterface
public interface TelemetryLogger {

    /**
     * Logs a message.
     *
     * @param level   severity, {@code INFO} or {@code WARNING}
     * @param message complete message
     * @param cause   the cause, or null
     */
    void log(System.Logger.Level level, String message, Throwable cause);

    /**
     * Logs to a {@code java.util.logging} logger, such as the one of a Bukkit or BungeeCord plugin.
     *
     * @param logger the target
     * @return the adapter
     */
    static TelemetryLogger of(Logger logger) {
        return (level, message, cause) -> logger.log(julLevel(level), message, cause);
    }

    private static Level julLevel(System.Logger.Level level) {
        return switch (level) {
            case ALL, TRACE, DEBUG -> Level.FINE;
            case INFO -> Level.INFO;
            case WARNING -> Level.WARNING;
            case ERROR, OFF -> Level.SEVERE;
        };
    }
}
