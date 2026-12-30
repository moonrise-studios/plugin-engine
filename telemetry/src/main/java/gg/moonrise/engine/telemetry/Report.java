package gg.moonrise.engine.telemetry;

import java.util.UUID;

/**
 * A built report. The body never changes, so every retry is recognized as the same report.
 */
record Report(UUID id, byte[] body) {

    /** Largest body the collector accepts. */
    static final int MAX_BYTES = 65_536;
}
