package gg.moonrise.engine.telemetry;

/**
 * A named value in the report.
 *
 * <p>Recording happens on any thread. Everything else is guarded by the reporter's lock. Accumulating metrics keep a
 * lifetime total that is never reset. A report carries the difference to the total of the last built report, so an
 * update that races with a report is counted in the next one instead of being lost.
 */
abstract class Metric {

    /** Largest integer the collector accepts, {@code 2^53 - 1}. */
    static final long MAX_INTEGER = 9_007_199_254_740_991L;
    static final double MAX_NUMBER = 1e15;

    final String name;
    final Recording recording;

    private boolean hookFailing;

    Metric(String name, Recording recording) {
        this.name = name;
        this.recording = recording;
    }

    /**
     * Appends {@code "name":{...}}.
     *
     * @param accumulatedOnly leave out sampled values and accumulators without new data
     * @return false, with undefined content appended, when there is nothing to report
     */
    abstract boolean write(StringBuilder json, boolean accumulatedOnly);

    /**
     * Marks everything appended by the last {@link #write} as reported.
     */
    void commit() {
    }

    /**
     * Reads the value from the plugin's hook, if there is one. Runs on the server thread.
     */
    void sample() {
    }

    final void sampleSafely(TelemetryLogger logger) {
        try {
            sample();
            hookFailing = false;
        } catch (Exception | LinkageError e) {
            // Log the first failure only, a broken hook fails on every report.
            if (!hookFailing) {
                logger.log(System.Logger.Level.WARNING, "Telemetry metric '" + name + "' could not be read", e);
            }
            hookFailing = true;
        }
    }

    final StringBuilder open(StringBuilder json, String type) {
        return json.append('"').append(name).append("\":{\"type\":\"").append(type).append('"');
    }

    static void requireNotNegative(long amount) {
        if (amount < 0) throw new IllegalArgumentException("amount must not be negative: " + amount);
    }

    /**
     * The unreported part of a total. Anything above the protocol maximum stays unreported until the next report.
     */
    static long delta(long total, long reported) {
        long delta = total - reported;
        return Long.compareUnsigned(delta, MAX_INTEGER) > 0 ? MAX_INTEGER : delta;
    }
}
